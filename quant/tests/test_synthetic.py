from datetime import date

import numpy as np

from app.data.synthetic import SecurityInfo, generate_prices

UNIVERSE = [
    SecurityInfo("XOM", "Energy"),
    SecurityInfo("CVX", "Energy"),
    SecurityInfo("COP", "Energy"),
    SecurityInfo("NEE", "Utilities"),
    SecurityInfo("DUK", "Utilities"),
    SecurityInfo("GOOGL", "Communication Services", "ALPHABET"),
    SecurityInfo("GOOG", "Communication Services", "ALPHABET"),
]
START, END = date(2023, 1, 2), date(2025, 12, 31)


def log_returns(df, ticker):
    closes = df[df["ticker"] == ticker]["close"].to_numpy()
    return np.diff(np.log(closes))


def test_same_seed_gives_same_prices():
    a = generate_prices(UNIVERSE, START, END, seed=1)
    b = generate_prices(UNIVERSE, START, END, seed=1)
    assert a.equals(b)


def test_one_row_per_business_day_and_positive_prices():
    df = generate_prices(UNIVERSE, START, END)
    per_ticker = df.groupby("ticker").size()
    assert per_ticker.nunique() == 1
    assert 750 < per_ticker.iloc[0] < 790  # about 3 years of trading days
    assert (df["close"] > 0).all()


def test_same_sector_stocks_are_more_correlated_than_cross_sector():
    df = generate_prices(UNIVERSE, START, END)
    same = np.corrcoef(log_returns(df, "XOM"), log_returns(df, "CVX"))[0, 1]
    cross = np.corrcoef(log_returns(df, "XOM"), log_returns(df, "DUK"))[0, 1]
    assert same > cross + 0.1


def test_share_classes_move_almost_identically():
    df = generate_prices(UNIVERSE, START, END)
    corr = np.corrcoef(log_returns(df, "GOOGL"), log_returns(df, "GOOG"))[0, 1]
    assert corr > 0.98


def test_missing_group_as_nan_does_not_link_unrelated_stocks():
    # Regression: pandas turns SQL NULL into NaN, which is truthy. It must not act as a shared group.
    universe = [SecurityInfo("XOM", "Energy", float("nan")), SecurityInfo("DUK", "Utilities", float("nan"))]
    df = generate_prices(universe, START, END)
    corr = np.corrcoef(log_returns(df, "XOM"), log_returns(df, "DUK"))[0, 1]
    assert corr < 0.6
