"""ML-DSA signatures between the services: the engine's results, and every queue message.

Each service has an ML-DSA-65 key of its own (the quant engine and the worker share the "quant" key)
and the public keys of the others, all made by the pki service. Off unless SIGNING_KEY_FILE is set.

What is signed is an unambiguous encoding of a flat string map, the same in Java
(com.taxaware.rebalancer.servicekeys.SignedMap):

    "v1;" + for each key in sorted order: len(key) ":" key "," len(value) ":" value ","

with lengths in UTF-8 bytes, so no value can be crafted to look like another field.
"""

from __future__ import annotations

import base64
import logging
import time
import uuid
from functools import lru_cache
from pathlib import Path

from cryptography.exceptions import InvalidSignature
from cryptography.hazmat.primitives.asymmetric.mldsa import MLDSA65PrivateKey, MLDSA65PublicKey
from cryptography.hazmat.primitives.serialization import load_pem_private_key, load_pem_public_key

from app.config import get_settings

# Fields added to a signed stream message. Everything else in the message is covered by "sig".
SIG, KEY_ID, MESSAGE_ID, ISSUED_AT = "sig", "sk", "mid", "ts"
MESSAGE_FIELDS = (SIG, KEY_ID, MESSAGE_ID, ISSUED_AT)
MAX_AGE_S = 7 * 24 * 3600  # older messages are refused: a week covers any outage the queue survives
RESULT_KIND = "OPTIMIZATION_RESULT"

log = logging.getLogger("security")


class Keys:
    def __init__(self, key_id: str, private: MLDSA65PrivateKey, trusted: dict[str, MLDSA65PublicKey]):
        self.key_id = key_id
        self.private = private
        self.trusted = trusted

    def sign(self, data: bytes) -> bytes:
        return self.private.sign(data)

    def verify(self, key_id: str, data: bytes, signature: bytes, allowed: set[str] | None = None) -> bool:
        if allowed is not None and key_id not in allowed:
            return False
        key = self.trusted.get(key_id)
        if key is None:
            return False
        try:
            key.verify(signature, data)
            return True
        except (InvalidSignature, ValueError):
            return False


def encode(fields: dict[str, str]) -> bytes:
    out = [b"v1;"]
    for k in sorted(fields):
        kb, vb = k.encode(), fields[k].encode()
        out += [str(len(kb)).encode(), b":", kb, b",", str(len(vb)).encode(), b":", vb, b","]
    return b"".join(out)


def decode(data: bytes) -> dict[str, str]:
    if not data.startswith(b"v1;"):
        raise ValueError("unknown encoding")
    i, out, pending = 3, {}, None
    while i < len(data):
        colon = data.index(b":", i)
        n = int(data[i:colon])
        start, end = colon + 1, colon + 1 + n
        if data[end : end + 1] != b",":
            raise ValueError("bad length")
        value = data[start:end].decode()
        if pending is None:
            pending = value
        else:
            out[pending] = value
            pending = None
        i = end + 1
    if pending is not None:
        raise ValueError("odd number of items")
    return out


@lru_cache
def keys() -> Keys | None:
    s = get_settings()
    if not s.signing_key_file:
        return None
    private = load_pem_private_key(Path(s.signing_key_file).read_bytes(), None)
    if not isinstance(private, MLDSA65PrivateKey):
        raise RuntimeError("SIGNING_KEY_FILE must be an ML-DSA-65 key")
    trusted: dict[str, MLDSA65PublicKey] = {}
    for pub in sorted(Path(s.trusted_keys_dir or "/nonexistent").glob("*.pub")):
        key = load_pem_public_key(pub.read_bytes())
        if not isinstance(key, MLDSA65PublicKey):
            raise RuntimeError(f"{pub} is not an ML-DSA-65 public key")
        trusted[pub.stem] = key
    if s.signing_key_id not in trusted:
        raise RuntimeError(f"No public key for this service's own key id {s.signing_key_id!r} in TRUSTED_KEYS_DIR")
    return Keys(s.signing_key_id, private, trusted)


# --- results ------------------------------------------------------------------------------------


def sign_result(run_id: int, portfolio_id: int, based_on_version: int | None, result_json: str) -> tuple | None:
    """(signed bytes, signature, key id) for a solved proposal, or None when signing is off."""
    k = keys()
    if k is None:
        return None
    envelope = encode(
        {
            "kind": RESULT_KIND,
            "run_id": str(run_id),
            "portfolio_id": str(portfolio_id),
            "based_on_version": "" if based_on_version is None else str(based_on_version),
            "key_id": k.key_id,
            "result": result_json,
        }
    )
    return envelope, k.sign(envelope), k.key_id


# --- stream messages ----------------------------------------------------------------------------


def message_bytes(stream: str, fields: dict[str, str]) -> bytes:
    body = {k: v for k, v in fields.items() if k != SIG}
    body["_stream"] = stream
    return encode(body)


def sign_message(stream: str, fields: dict[str, str]) -> dict[str, str]:
    """The fields plus key id, a unique id, the time and the signature (unchanged when signing is off)."""
    k = keys()
    if k is None:
        return fields
    out = {f: v for f, v in fields.items() if f not in MESSAGE_FIELDS}
    out[KEY_ID] = k.key_id
    out[MESSAGE_ID] = uuid.uuid4().hex
    out[ISSUED_AT] = str(int(time.time() * 1000))
    out[SIG] = base64.b64encode(k.sign(message_bytes(stream, out))).decode()
    return out


def check_message(r, stream: str, entry_id: str, fields: dict[str, str], allowed: set[str] | None = None) -> str | None:
    """None if the message is genuine and new; otherwise why it was refused.

    A replay is the same signed message added to the stream again: its id is remembered (with the
    stream entry it arrived as) for as long as messages are accepted, so a re-delivery of the same
    entry still passes while a copy under a new entry does not.
    """
    k = keys()
    if k is None:
        return None
    if not fields.get(SIG):
        return "unsigned"
    try:
        signature = base64.b64decode(fields[SIG], validate=True)
    except ValueError:
        return "bad signature"
    if not k.verify(fields.get(KEY_ID, ""), message_bytes(stream, fields), signature, allowed):
        return "bad signature or untrusted key"
    try:
        age_s = time.time() - int(fields.get(ISSUED_AT, "")) / 1000
    except ValueError:
        return "no time"
    if age_s > MAX_AGE_S:
        return "too old"
    seen_key = f"msg:seen:{fields[MESSAGE_ID]}"
    if not r.set(seen_key, entry_id, nx=True, ex=MAX_AGE_S):
        first = r.get(seen_key)
        if first != entry_id:
            return f"replay of {first}"
    return None


def alert(what: str, detail: str) -> None:
    log.error("SECURITY_ALERT %s: %s", what, detail)
