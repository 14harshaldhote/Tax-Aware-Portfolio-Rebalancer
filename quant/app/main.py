"""Quant engine: pure maths over prices and lots. Reads the database, writes only proposals."""

from fastapi import FastAPI
from pydantic import BaseModel
from sqlalchemy import text

from app import db

app = FastAPI(
    title="Rebalancer Quant Engine",
    version="0.1.0",
    description="Risk, tax-loss harvesting and optimisation. Internal service: called by the Spring API only.",
)


class Health(BaseModel):
    status: str
    database: str


class PriceSummary(BaseModel):
    securities: int
    rows: int
    first_date: str | None
    last_date: str | None


@app.get("/health", response_model=Health)
def health() -> Health:
    up = db.database_is_up()
    return Health(status="ok" if up else "degraded", database="up" if up else "down")


@app.get("/prices/summary", response_model=PriceSummary)
def price_summary() -> PriceSummary:
    """How much price history is loaded. Handy to confirm the seed or nightly ingest ran."""
    with db.get_engine().connect() as conn:
        row = conn.execute(
            text(
                "SELECT COUNT(DISTINCT security_id), COUNT(*), MIN(price_date), MAX(price_date) FROM price_daily"
            )
        ).one()
    return PriceSummary(
        securities=row[0],
        rows=row[1],
        first_date=row[2].isoformat() if row[2] else None,
        last_date=row[3].isoformat() if row[3] else None,
    )
