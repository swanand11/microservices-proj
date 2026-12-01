"""Create deterministic, clearly labelled market history for a local demo."""

import csv
from datetime import date, datetime, timezone
import json
import math
from pathlib import Path
import random
from datetime import timedelta
import os
import sys
import pandas as pd
from app.csv_manager import save_synthetic_history
from app.series_store import save_series

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import pandas as pd
from app.csv_manager import save_synthetic_history
from app.series_store import save_series


BASE_DIR = Path(__file__).resolve().parents[1]
HISTORY_DIR = BASE_DIR / "data" / "historical_prices"
SOURCE = "Synthetic demo data"
STOCKS = {
    "INFY": (1_520.0, 0.92, 0.010, 20261122),
    "TCS": (3_680.0, 0.78, 0.008, 20261123),
    "HDFCBANK": (1_710.0, 1.08, 0.009, 20261124),
}


def read_sensex():
    path = HISTORY_DIR / "SENSEX.csv"
    generate = not path.exists()
    if path.exists() and os.getenv("PORTFOLENS_DEMO_MODE", "false").lower() in {"1", "true", "yes", "on"}:
        metadata_path = path.with_suffix(".metadata.json")
        metadata = json.loads(metadata_path.read_text(encoding="utf-8")) if metadata_path.exists() else {}
        generate = metadata.get("source") != SOURCE
    if generate:
        HISTORY_DIR.mkdir(parents=True, exist_ok=True)
        today = date.today()
        first = today - timedelta(days=365 * 5)
        rng = random.Random(20261128)
        close = 70_000.0
        rows = []
        current = first
        while current <= today:
            if current.weekday() < 5:
                close *= 1.0 + max(-0.035, min(0.035, 0.00035 + rng.gauss(0.0002, 0.007)))
                rows.append((current, close))
            current += timedelta(days=1)
        with path.open("w", newline="", encoding="utf-8") as output:
            writer = csv.writer(output)
            writer.writerow(["date", "open", "high", "low", "close", "adjusted_close", "volume"])
            writer.writerows((day.isoformat(), value, value, value, value, value, 0) for day, value in rows)
        path.with_suffix(".metadata.json").write_text(json.dumps({
            "source": SOURCE,
            "downloaded_at": datetime.now(timezone.utc).isoformat(),
            "price_policy": "Generated deterministic benchmark; not actual market observations.",
            "synthetic": True,
        }, indent=2) + "\n", encoding="utf-8")
        return rows
    with path.open(newline="", encoding="utf-8") as source:
        rows = [
            (date.fromisoformat(row["date"]), float(row["close"]))
            for row in csv.DictReader(source)
            if row.get("date") and row.get("close")
        ]
    if len(rows) < 35:
        raise SystemExit("At least 35 Sensex observations are required for a useful demo.")
    if len(rows) < 35:
        raise SystemExit("At least 35 Sensex observations are required for a useful demo.")
    return sorted(rows)


def write_stock(symbol, base_price, beta, daily_volatility, seed, benchmark):
    path = HISTORY_DIR / f"{symbol}.csv"
    metadata_path = HISTORY_DIR / f"{symbol}.metadata.json"
    if path.exists():
        existing = json.loads(metadata_path.read_text(encoding="utf-8")) if metadata_path.exists() else {}
        if existing.get("source") != SOURCE and os.getenv("PORTFOLENS_DEMO_MODE", "false").lower() not in {"1", "true", "yes", "on"}:
            raise SystemExit(f"Refusing to replace non-demo market history: {path}")

    rng = random.Random(seed)
    previous_benchmark = benchmark[0][1]
    close = base_price
    rows = []
    for index, (trading_date, sensex_close) in enumerate(benchmark):
        benchmark_return = sensex_close / previous_benchmark - 1.0 if index else 0.0
        cyclical = 0.00012 * math.sin(index / 17.0) + 0.00006 * math.cos(index / 41.0)
        daily_return = max(-0.045, min(0.045, cyclical + beta * benchmark_return + rng.gauss(0.0, daily_volatility)))
        open_price = close * (1.0 + rng.gauss(0.0, 0.0022))
        close *= 1.0 + daily_return
        high = max(open_price, close) * (1.0 + abs(rng.gauss(0.0025, 0.002)))
        low = min(open_price, close) * (1.0 - abs(rng.gauss(0.0025, 0.002)))
        volume = rng.randint(250_000, 8_500_000)
        rows.append((trading_date.isoformat(), open_price, high, low, close, close, volume))
        previous_benchmark = sensex_close

    HISTORY_DIR.mkdir(parents=True, exist_ok=True)
    with path.open("w", newline="", encoding="utf-8") as output:
        writer = csv.writer(output)
        writer.writerow(["date", "open", "high", "low", "close", "adjusted_close", "volume"])
        writer.writerows((day, *(f"{value:.8f}" for value in values[:5]), values[5]) for day, *values in rows)
    metadata_path.write_text(json.dumps({
        "source": SOURCE,
        "downloaded_at": datetime.now(timezone.utc).isoformat(),
        "price_policy": "Generated deterministic demo series; not actual market observations. Returns loosely follow historical Sensex changes with seeded daily variation.",
        "synthetic": True,
    }, indent=2) + "\n", encoding="utf-8")
    print(f"{symbol}: wrote {len(rows)} synthetic observations ({rows[0][0]} to {rows[-1][0]})")
    return path, len(rows)


def main():
    benchmark = read_sensex()
    # Persist the synthetic benchmark in the same market-data store used by analytics.
    sensex_path = HISTORY_DIR / "SENSEX.csv"
    sensex_path.with_suffix(".metadata.json").write_text(json.dumps({
        "source": SOURCE,
        "downloaded_at": datetime.now(timezone.utc).isoformat(),
        "price_policy": "Generated deterministic benchmark; not actual market observations.",
        "synthetic": True,
    }, indent=2) + "\n", encoding="utf-8")
    save_synthetic_history("sensex", pd.DataFrame([
        {"date": day, "open": value, "high": value, "low": value, "close": value,
         "adjusted_close": value, "volume": 0}
        for day, value in benchmark
    ]), "Generated deterministic benchmark; not actual market observations.")
    save_series("sensex", benchmark, SOURCE, date.today())
    # A synthetic, stable annual risk-free rate keeps demo analytics independent
    # of RBI availability. Stored as percent, consistent with RBI WSS values.
    weekly_gsec = []
    current = date.today() - timedelta(days=365 * 5)
    while current <= date.today():
        if current.weekday() == 4:
            weekly_gsec.append((current, 6.5))
        current += timedelta(days=1)
    save_series("gsec10y", weekly_gsec, SOURCE, date.today())
    for symbol, (base_price, beta, volatility, seed) in STOCKS.items():
        path, _ = write_stock(symbol, base_price, beta, volatility, seed, benchmark)
        stock_frame = pd.read_csv(path, parse_dates=["date"])
        save_synthetic_history(symbol, stock_frame, "Generated deterministic demo series; not actual market observations.")


if __name__ == "__main__":
    main()
