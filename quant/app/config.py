from functools import lru_cache

from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    """Configuration read from environment variables (see docker-compose.yml)."""

    model_config = SettingsConfigDict(env_file=".env", extra="ignore")

    database_url: str = "postgresql+psycopg://rebalancer:rebalancer@localhost:5432/rebalancer"
    redis_url: str = "redis://localhost:6379/0"
    # Internal TLS (docker-compose.yml): with a rediss:// URL, Redis is reached over mutual TLS 1.3 with
    # the ML-KEM hybrid key exchange and ML-DSA certificates from the stack's own authority.
    tls_ca_file: str | None = None
    tls_cert_file: str | None = None
    tls_key_file: str | None = None
    # Hybrid ML-DSA-65 + Ed25519 signatures on results and queue messages (app/signing.py): this service's
    # key and a folder of trusted public keys named <key id>.pub. Off when no key file is set.
    signing_key_id: str = "quant"
    signing_key_file: str | None = None
    trusted_keys_dir: str | None = None
    # A separate port for Prometheus, whose Go TLS can't check ML-DSA certificates: TLS with an ECDSA
    # certificate from the metrics authority, still with the X25519MLKEM768 key exchange (OPENSSL_CONF).
    metrics_port: int | None = None
    metrics_cert_file: str | None = None
    metrics_key_file: str | None = None
    # What a solve does when the price data is stale or incomplete (app/market_data.py):
    # "warn" logs and goes ahead (fine for a demo with old seed data), "block" fails the run.
    price_staleness_policy: str = "warn"


@lru_cache
def get_settings() -> Settings:
    return Settings()
