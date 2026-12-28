"""Hybrid ML-DSA-65 + Ed25519 signatures on messages and results (app/signing.py); the worker refusing forgeries."""

import base64
import time
import uuid

import fakeredis
import pytest
from cryptography.hazmat.primitives import serialization as ser
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
from cryptography.hazmat.primitives.asymmetric.mldsa import MLDSA65PrivateKey

from app import config, events, signing, worker

# The same vector is in api/.../servicekeys/SignedMapTest.java: both sides must make identical bytes.
VECTOR = "v1;1:a,1:1,4:kind,3:x:y,6:run_id,0:,5:\u00e9t\u00e9,2:ok,"
STREAM = events.OPTIMIZATION_REQUESTED


class Hybrid:
    """An ML-DSA-65 key and an Ed25519 key, as the pki service makes them."""

    def __init__(self, pq=None, classic=None):
        self.pq = pq or MLDSA65PrivateKey.generate()
        self.classic = classic or Ed25519PrivateKey.generate()

    def sign(self, data):
        return signing.join(self.pq.sign(data), self.classic.sign(data))


def pem_private(k):
    one = lambda x: x.private_bytes(ser.Encoding.PEM, ser.PrivateFormat.PKCS8, ser.NoEncryption())  # noqa: E731
    return one(k.pq) + one(k.classic) if isinstance(k, Hybrid) else one(k)


def pem_public(k):
    one = lambda x: x.public_key().public_bytes(ser.Encoding.PEM, ser.PublicFormat.SubjectPublicKeyInfo)  # noqa: E731
    return one(k.pq) + one(k.classic) if isinstance(k, Hybrid) else one(k)


def mid_for(key):
    raw = (key.pq if isinstance(key, Hybrid) else key).public_key().public_bytes_raw()
    return base64.b16encode(raw[:8]).decode() + uuid.uuid4().hex[:8]


@pytest.fixture
def keys(tmp_path, monkeypatch):
    """The quant service's key, and trusted public keys for "api" and "quant", as the pki service lays them out."""
    made = {name: Hybrid() for name in ("api", "quant", "stranger")}
    trusted = tmp_path / "trusted"
    trusted.mkdir()
    for name in ("api", "quant"):
        (trusted / f"{name}.pub").write_bytes(pem_public(made[name]))
    (tmp_path / "sign.key").write_bytes(pem_private(made["quant"]))
    monkeypatch.setenv("SIGNING_KEY_FILE", str(tmp_path / "sign.key"))
    monkeypatch.setenv("TRUSTED_KEYS_DIR", str(trusted))
    config.get_settings.cache_clear()
    signing.keys.cache_clear()
    yield made
    config.get_settings.cache_clear()
    signing.keys.cache_clear()


@pytest.fixture
def r():
    return fakeredis.FakeRedis(decode_responses=True)


def signed_as(key, key_id, stream, fields, ts=None):
    out = {
        **fields,
        "sk": key_id,
        "mid": mid_for(key),
        "ts": str(ts if ts is not None else int(time.time() * 1000)),
    }
    out["sig"] = base64.b64encode(key.sign(signing.message_bytes(stream, out))).decode()
    return out


def test_encoding_matches_the_java_side():
    assert signing.encode({"run_id": "", "kind": "x:y", "a": "1", "\u00e9t\u00e9": "ok"}) == VECTOR.encode()
    assert signing.decode(VECTOR.encode()) == {"a": "1", "kind": "x:y", "run_id": "", "\u00e9t\u00e9": "ok"}


@pytest.mark.parametrize("bad", [b"v2;1:a,1:b,", b"v1;5:a,1:b,", b"v1;1:a,"])
def test_decode_refuses_what_is_not_an_encoding(bad):
    with pytest.raises(ValueError):
        signing.decode(bad)


def test_off_without_a_key(r, monkeypatch):
    monkeypatch.delenv("SIGNING_KEY_FILE", raising=False)
    config.get_settings.cache_clear()
    signing.keys.cache_clear()
    assert signing.sign_message(STREAM, {"a": "1"}) == {"a": "1"}
    assert signing.check_message(r, STREAM, "1-0", {"a": "1"}) is None
    assert signing.sign_result(1, 2, 3, "{}") is None


def test_a_signed_message_passes_and_a_redelivery_too(keys, r):
    m = signing.sign_message(STREAM, {"run_id": "7"})
    assert m["sk"] == "quant" and m["sig"]
    assert signing.check_message(r, STREAM, "1-0", m, {"quant"}) is None
    assert signing.check_message(r, STREAM, "1-0", m, {"quant"}) is None


def test_changed_unsigned_moved_or_wrong_sender_is_refused(keys, r):
    m = signing.sign_message(STREAM, {"run_id": "7"})
    assert signing.check_message(r, STREAM, "1-0", {**m, "run_id": "8"}, {"quant"})
    assert signing.check_message(r, STREAM, "1-0", {"run_id": "7"}, {"quant"}) == "unsigned"
    assert signing.check_message(r, events.OPTIMIZATION_COMPLETED, "1-0", m, {"quant"})
    assert signing.check_message(r, STREAM, "1-0", m, {"api"})


def test_a_stranger_using_a_trusted_name_is_refused(keys, r):
    forged = signed_as(keys["stranger"], "api", STREAM, {"run_id": "7"})
    assert signing.check_message(r, STREAM, "1-0", forged, {"api"})


def test_a_copy_under_a_new_entry_is_a_replay(keys, r):
    m = signed_as(keys["api"], "api", STREAM, {"run_id": "7"})
    assert signing.check_message(r, STREAM, "1-0", m, {"api"}) is None
    assert signing.check_message(r, STREAM, "2-0", m, {"api"}) == "replay of 1-0"


def test_an_old_message_is_refused(keys, r):
    old = signed_as(keys["api"], "api", STREAM, {"run_id": "7"}, ts=int((time.time() - 8 * 86400) * 1000))
    assert signing.check_message(r, STREAM, "1-0", old, {"api"}) == "too old"


def test_a_signed_result_names_its_run_and_verifies(keys):
    envelope, sig, key_id = signing.sign_result(5, 9, 3, '{"buys": []}')
    assert key_id == "quant"
    pq_sig, classic_sig = signing.split(sig)
    keys["quant"].pq.public_key().verify(pq_sig, envelope)
    keys["quant"].classic.public_key().verify(classic_sig, envelope)
    assert signing.decode(envelope) == {
        "kind": "OPTIMIZATION_RESULT",
        "run_id": "5",
        "portfolio_id": "9",
        "based_on_version": "3",
        "key_id": "quant",
        "result": '{"buys": []}',
    }


def test_the_worker_parks_a_forged_request_without_solving_it(keys, r, monkeypatch):
    events.ensure_group(r, STREAM, worker.GROUP)
    solved = []
    monkeypatch.setattr(worker, "handle", lambda *a: solved.append(a))
    failed = []
    monkeypatch.setattr(worker.repository, "fail_open_run", lambda *a: failed.append(a))
    forged = signed_as(keys["stranger"], "api", STREAM, {"run_id": "7", "portfolio_id": "1"})
    r.xadd(STREAM, forged)
    worker.process_batch(r, "w1")

    assert solved == [] and failed == []
    assert r.xpending(STREAM, worker.GROUP)["pending"] == 0
    parked = r.xrange(STREAM + events.DEAD_LETTER_SUFFIX)
    assert len(parked) == 1 and parked[0][1]["dlq_error"].startswith("refused: ")


def test_the_worker_takes_a_genuine_request(keys, r, monkeypatch):
    events.ensure_group(r, STREAM, worker.GROUP)
    solved = []
    monkeypatch.setattr(worker, "handle", lambda r_, fields, consumer: solved.append(fields["run_id"]))
    r.xadd(STREAM, signed_as(keys["api"], "api", STREAM, {"run_id": "7", "portfolio_id": "1"}))
    worker.process_batch(r, "w1")
    assert solved == ["7"]


def test_a_hybrid_signer_must_send_both_halves_and_both_must_hold(keys, r):
    api = keys["api"]
    stranger = keys["stranger"]
    fields = {"run_id": "7"}
    pq_only = signed_as(api.pq, "api", STREAM, fields)
    assert signing.check_message(r, STREAM, "1-0", pq_only, {"api"}) == "bad signature or untrusted key"
    for half in (Hybrid(api.pq, stranger.classic), Hybrid(stranger.pq, api.classic)):
        forged = signed_as(half, "api", STREAM, fields)
        assert signing.check_message(r, STREAM, "1-0", forged, {"api"}) == "bad signature or untrusted key"
    assert signing.check_message(r, STREAM, "1-0", signed_as(api, "api", STREAM, fields), {"api"}) is None


def test_split_refuses_what_is_not_two_parts():
    for bad in (b"", b"\x00\x00\x00\x00ab", b"\x00\x00\x00\x09abc", b"\xff\xff\xff\xffabcdef"):
        with pytest.raises(ValueError):
            signing.split(bad)
    assert signing.split(signing.join(b"pq", b"ed")) == (b"pq", b"ed")


def test_an_older_plain_ml_dsa_volume_still_works(tmp_path, monkeypatch, r):
    quant = MLDSA65PrivateKey.generate()
    trusted = tmp_path / "trusted"
    trusted.mkdir()
    (trusted / "quant.pub").write_bytes(pem_public(quant))
    (tmp_path / "sign.key").write_bytes(pem_private(quant))
    monkeypatch.setenv("SIGNING_KEY_FILE", str(tmp_path / "sign.key"))
    monkeypatch.setenv("TRUSTED_KEYS_DIR", str(trusted))
    config.get_settings.cache_clear()
    signing.keys.cache_clear()
    try:
        assert signing.keys().hybrid is False
        m = signing.sign_message(STREAM, {"run_id": "7"})
        assert signing.check_message(r, STREAM, "1-0", m, {"quant"}) is None
    finally:
        config.get_settings.cache_clear()
        signing.keys.cache_clear()


def test_a_key_that_does_not_match_its_public_file_stops_start_up(tmp_path, monkeypatch):
    mine, other = Hybrid(), Hybrid()
    trusted = tmp_path / "trusted"
    trusted.mkdir()
    (trusted / "quant.pub").write_bytes(pem_public(Hybrid(mine.pq, other.classic)))
    (tmp_path / "sign.key").write_bytes(pem_private(mine))
    monkeypatch.setenv("SIGNING_KEY_FILE", str(tmp_path / "sign.key"))
    monkeypatch.setenv("TRUSTED_KEYS_DIR", str(trusted))
    config.get_settings.cache_clear()
    signing.keys.cache_clear()
    try:
        with pytest.raises(RuntimeError, match="does not match"):
            signing.keys()
    finally:
        config.get_settings.cache_clear()
        signing.keys.cache_clear()
