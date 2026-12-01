"""Write the engine's OpenAPI schema to contracts/quant-openapi.json.

The snapshot is the contract between the Spring API and this engine. A Python test fails
when the live schema drifts from it, and a Java test checks the Spring DTOs against it, so
a field renamed on one side can't silently turn into a null on the other.

    python -m app.openapi_snapshot          # from quant/, after changing a request or response model
"""

import json
from pathlib import Path
from typing import Any

from app.main import app

SNAPSHOT = Path(__file__).resolve().parents[2] / "contracts" / "quant-openapi.json"


def current() -> dict[str, Any]:
    return app.openapi()


def render(schema: dict[str, Any]) -> str:
    return json.dumps(schema, indent=2, sort_keys=True) + "\n"


if __name__ == "__main__":
    SNAPSHOT.write_text(render(current()))
    print(f"wrote {SNAPSHOT}")
