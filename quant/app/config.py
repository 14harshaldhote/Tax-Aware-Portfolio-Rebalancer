from functools import lru_cache

from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    """Configuration read from environment variables (see docker-compose.yml)."""

    model_config = SettingsConfigDict(env_file=".env", extra="ignore")

    database_url: str = "postgresql+psycopg://rebalancer:rebalancer@localhost:5432/rebalancer"
    redis_url: str = "redis://localhost:6379/0"
    # What a solve does when the price data is stale or incomplete (app/market_data.py):
    # "warn" logs and goes ahead (fine for a demo with old seed data), "block" fails the run.
    price_staleness_policy: str = "warn"


@lru_cache
def get_settings() -> Settings:
    return Settings()
