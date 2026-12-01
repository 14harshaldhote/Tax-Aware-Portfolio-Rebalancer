"""Download real daily prices from Stooq (free, no API key) into data/raw/, one CSV per ticker.

    python -m scripts.fetch_prices            # run on your own machine
    python -m scripts.seed --force --csv-dir data/raw

Stooq URL format: https://stooq.com/q/d/l/?s=aapl.us&i=d . Closes are split-adjusted, not
dividend-adjusted, which is fine for this project. Free sources change without notice; if a ticker
fails, the synthetic data still works.
"""

from __future__ import annotations

import time
import urllib.request
from pathlib import Path

from sqlalchemy import text

from app.db import get_engine

OUT_DIR = Path("data/raw")


def main() -> None:
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    with get_engine().connect() as conn:
        tickers = [r[0] for r in conn.execute(text("SELECT ticker FROM security ORDER BY ticker"))]
    for ticker in tickers:
        symbol = ticker.replace(".", "-").lower()
        url = f"https://stooq.com/q/d/l/?s={symbol}.us&i=d"
        target = OUT_DIR / f"{symbol}.csv"
        try:
            with urllib.request.urlopen(url, timeout=30) as resp:
                body = resp.read()
            if not body.startswith(b"Date"):
                raise ValueError("unexpected response")
            target.write_bytes(body)
            print(f"ok   {ticker}")
        except Exception as exc:  # noqa: BLE001 - keep going: one bad ticker should not stop the rest
            print(f"FAIL {ticker}: {exc}")
        time.sleep(0.5)  # be polite to a free service


if __name__ == "__main__":
    main()
