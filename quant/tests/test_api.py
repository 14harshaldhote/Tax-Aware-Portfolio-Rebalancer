from fastapi.testclient import TestClient

from app import db
from app.main import app

client = TestClient(app)


def test_health_reports_database_up(monkeypatch):
    monkeypatch.setattr(db, "database_is_up", lambda: True)
    assert client.get("/health").json() == {"status": "ok", "database": "up"}


def test_health_degrades_when_database_down(monkeypatch):
    monkeypatch.setattr(db, "database_is_up", lambda: False)
    body = client.get("/health").json()
    assert body == {"status": "degraded", "database": "down"}


def test_openapi_is_published():
    assert client.get("/openapi.json").status_code == 200


def test_optimize_accepts_null_optional_fields():
    # Regression: the Spring client may send explicit nulls for optional parameters.
    from app.main import OptimizeRequest

    req = OptimizeRequest.model_validate({"portfolio_id": 1, "kappa": None, "gain_budget": None, "run_id": None})
    assert req.kappa is None and req.lambda_tax == 0.05
