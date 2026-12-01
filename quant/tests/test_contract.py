"""The committed OpenAPI snapshot is the contract the Spring API is tested against.

If this fails you changed a request or response model. Check the Java DTOs in
api/.../quant/QuantDtos.java still match, then refresh the snapshot:

    python -m app.openapi_snapshot
"""

from app.openapi_snapshot import SNAPSHOT, current, render


def test_the_schema_matches_the_committed_contract():
    committed = SNAPSHOT.read_text()
    assert render(current()) == committed, (
        "The engine's API changed. Check QuantDtos.java, then run `python -m app.openapi_snapshot`."
    )
