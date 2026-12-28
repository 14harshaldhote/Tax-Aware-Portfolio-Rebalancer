"""Internal TLS settings: Redis over rediss:// must come with the stack's certificates."""

import pytest

from app import events
from app.config import Settings


def _settings(monkeypatch, **kw):
    s = Settings(**kw)
    monkeypatch.setattr(events, "get_settings", lambda: s)
    return s


def test_plain_redis_by_default(monkeypatch):
    _settings(monkeypatch, redis_url="redis://localhost:6379/0")
    r = events.client()
    assert r.connection_pool.connection_kwargs.get("ssl_certfile") is None


def test_rediss_without_certificates_refuses_to_start(monkeypatch):
    _settings(monkeypatch, redis_url="rediss://redis:6379/0")
    with pytest.raises(RuntimeError, match="TLS_CA_FILE"):
        events.client()


def test_rediss_uses_mutual_tls_and_checks_the_name(monkeypatch):
    _settings(
        monkeypatch,
        redis_url="rediss://redis:6379/0",
        tls_ca_file="/pki/ca.crt",
        tls_cert_file="/pki/tls.crt",
        tls_key_file="/pki/tls.key",
    )
    kw = events.client().connection_pool.connection_kwargs
    assert kw["ssl_ca_certs"] == "/pki/ca.crt"
    assert kw["ssl_certfile"] == "/pki/tls.crt"
    assert kw["ssl_keyfile"] == "/pki/tls.key"
    assert kw["ssl_cert_reqs"] == "required"
    assert kw["ssl_check_hostname"] is True
