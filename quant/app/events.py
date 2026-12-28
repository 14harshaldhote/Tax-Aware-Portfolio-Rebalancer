"""Redis Streams: the event log shared by the Spring API and the quant engine.

Why Streams and not Pub/Sub: a stream keeps its messages. A consumer group remembers what each
reader has acknowledged, so a worker that crashes mid-job gets the message again on restart
(pending entries), and two workers in the same group split the load instead of both doing it.
That is the part of Kafka this project needs, without running a Kafka cluster.

Stream names (also in the Spring Streams class):
    optimization.requested   API -> quant worker: run this proposal
    optimization.completed   quant worker -> API: run finished (COMPLETED or FAILED)
    prices.eod.loaded        seed/price job -> API: new prices, clear price-dependent caches
    trades.executed          API -> anyone: a proposal was approved and traded
"""

from __future__ import annotations

import logging

import redis

from app import signing
from app.config import get_settings

OPTIMIZATION_REQUESTED = "optimization.requested"
OPTIMIZATION_COMPLETED = "optimization.completed"
PRICES_LOADED = "prices.eod.loaded"
DEAD_LETTER_SUFFIX = ".dlq"  # <stream>.dlq: messages that kept failing, parked for a person (see DeadLetters.java)
MAX_LEN = 10_000  # keep roughly the last 10k events per stream; older ones are trimmed

log = logging.getLogger(__name__)


def client() -> redis.Redis:
    s = get_settings()
    if s.redis_url.startswith("rediss://"):
        if not (s.tls_ca_file and s.tls_cert_file and s.tls_key_file):
            raise RuntimeError("rediss:// needs TLS_CA_FILE, TLS_CERT_FILE and TLS_KEY_FILE")
        # The key exchange (X25519MLKEM768 only) and TLS 1.3 come from OPENSSL_CONF in the container.
        return redis.Redis.from_url(
            s.redis_url,
            decode_responses=True,
            ssl_ca_certs=s.tls_ca_file,
            ssl_certfile=s.tls_cert_file,
            ssl_keyfile=s.tls_key_file,
            ssl_cert_reqs="required",
            ssl_check_hostname=True,
        )
    return redis.Redis.from_url(s.redis_url, decode_responses=True)


def publish(r: redis.Redis, stream: str, fields: dict[str, object]) -> str:
    """XADD with approximate trimming. Values are sent as strings (streams store strings)."""
    values = signing.sign_message(stream, {k: "" if v is None else str(v) for k, v in fields.items()})
    # dict(...) gives mypy a fresh dict it can type as xadd expects (dict is invariant).
    message_id = r.xadd(stream, dict(values.items()), maxlen=MAX_LEN, approximate=True)
    return str(message_id)


def ensure_group(r: redis.Redis, stream: str, group: str) -> None:
    """Create the consumer group (and the stream) if missing, reading from the start of the stream."""
    try:
        r.xgroup_create(stream, group, id="0", mkstream=True)
    except redis.ResponseError as e:
        if "BUSYGROUP" not in str(e):
            raise


def publish_quietly(stream: str, fields: dict[str, object]) -> None:
    """Best-effort publish for notifications: a Redis outage must not fail the caller's job."""
    try:
        publish(client(), stream, fields)
    except redis.RedisError as e:
        log.warning("Could not publish to %s: %s", stream, e)
