from datetime import date, datetime, timezone
from zoneinfo import ZoneInfo
from fastapi import APIRouter, Depends, Header, HTTPException, Query
import hmac
import pandas as pd
from .collector import download_bulk, download_stock, fetch_ticker_history
from .config import DEMO_MODE, MARKET_DATA_SERVICE_KEY, MAX_HISTORY_RECORDS, RISK_FREE_ANNUAL_RATE, SENSEX_YAHOO_TICKER
from .csv_manager import load_history, save_history
from .rbi_gsec import SOURCE as RBI_GSEC_SOURCE, get_gsec10y_history
from .schemas import BulkDownloadRequest, DownloadRequest, HistoricalPriceOut, HistoryOut, PriceRecord, SeriesHistoryOut, SeriesRecord, StockOut
from .stock_master import load_stocks, resolve_stock

VALID_PERIODS = {"1mo", "3mo", "6mo", "1y", "2y", "5y", "max"}
MARKET_SERIES = {"sensex": SENSEX_YAHOO_TICKER}
MARKET_TZ = ZoneInfo("Asia/Kolkata")


def require_internal_service(supplied: str | None = Header(default=None, alias="X-Internal-Service-Key")):
    if not MARKET_DATA_SERVICE_KEY:
        raise HTTPException(status_code=503, detail="Internal market-data key is not configured")
    if supplied is None or not hmac.compare_digest(MARKET_DATA_SERVICE_KEY, supplied):
        raise HTTPException(status_code=401, detail="Internal service authentication is required")


router = APIRouter(prefix="/api/market")
protected_router = APIRouter(prefix="/api/market", dependencies=[Depends(require_internal_service)])


def _stock_or_404(symbol: str):
    stock = resolve_stock(symbol)
    if stock is None or not stock.active:
        raise HTTPException(status_code=404, detail="Supported active stock not found")
    return stock


@router.get("/health")
def health():
    return {"status": "ok", "service": "market-data", "timestamp": datetime.now(timezone.utc)}


@protected_router.get("/stocks", response_model=list[StockOut])
def stocks(q: str | None = None, sector: str | None = None):
    values = [s for s in load_stocks().values() if s.active]
    if q:
        term = q.strip().casefold()
        values = [s for s in values if term in s.symbol.casefold() or term in s.company_name.casefold()]
    if sector:
        values = [s for s in values if (s.sector or "").casefold() == sector.strip().casefold()]
    return [StockOut(symbol=s.symbol, company_name=s.company_name, yahoo_ticker=s.yahoo_ticker, exchange=s.exchange, sector=s.sector, industry=s.industry, active=s.active) for s in sorted(values, key=lambda item: item.symbol)]


@protected_router.get("/stocks/{symbol}/history", response_model=HistoryOut)
def history(symbol: str, start: date | None = None, end: date | None = None, period: str | None = None, offset: int = Query(0, ge=0), limit: int = Query(500, ge=1, le=MAX_HISTORY_RECORDS)):
    stock = _stock_or_404(symbol)
    if start and end and start > end:
        raise HTTPException(status_code=422, detail="start must be on or before end")
    if period and period not in VALID_PERIODS:
        raise HTTPException(status_code=422, detail=f"period must be one of {sorted(VALID_PERIODS)}")
    frame, metadata = load_history(stock.symbol)
    if metadata.get("source") == "Synthetic demo data" and not DEMO_MODE:
        frame = pd.DataFrame()
    observed_dates = pd.to_datetime(frame["date"], errors="coerce").dt.date if not frame.empty else []
    needs_refresh = frame.empty
    if observed_dates is not None and len(observed_dates):
        if start and min(observed_dates) > start: needs_refresh = True
        if end and max(observed_dates) < end - pd.Timedelta(days=7): needs_refresh = True
        if period and not start and not end:
            required_days = {"1mo":31,"3mo":93,"6mo":186,"1y":366,"2y":732,"5y":1830}.get(period)
            if required_days and min(observed_dates) > date.today() - pd.Timedelta(days=required_days): needs_refresh = True
        if period == "max" and min(observed_dates) > date.today() - pd.Timedelta(days=2920): needs_refresh = True
    if needs_refresh and not (metadata.get("source") == "Synthetic demo data" and DEMO_MODE):
        # Synthetic rows are only exposed when explicit local demo mode is enabled.
        # Attempt a real Yahoo download for the requested window and otherwise report no data.
        try:
            if start or end:
                range_start = start or ((end or date.today()) - pd.Timedelta(days=1830))
                range_end = (end or date.today()) + pd.Timedelta(days=1)
                downloaded = fetch_ticker_history(stock.yahoo_ticker, start=str(range_start), end=str(range_end))
            else:
                downloaded = fetch_ticker_history(stock.yahoo_ticker, period=period or "5y")
            if downloaded is not None and not downloaded.empty:
                save_history(stock.symbol, downloaded)
                frame, metadata = load_history(stock.symbol)
        except Exception as exc:
            raise HTTPException(status_code=502, detail="Could not retrieve historical market data from Yahoo Finance") from exc
    if frame.empty:
        return HistoryOut(symbol=stock.symbol, company_name=stock.company_name, yahoo_ticker=stock.yahoo_ticker, exchange=stock.exchange, data_start_date=None, data_end_date=None, last_updated=None, source=None, total_records=0, offset=offset, limit=limit, records=[])
    frame["date"] = pd.to_datetime(frame["date"]).dt.date
    if start: frame = frame[frame["date"] >= start]
    if end: frame = frame[frame["date"] <= end]
    if period and not start and not end:
        days = {"1mo": 31, "3mo": 93, "6mo": 186, "1y": 366, "2y": 732, "5y": 1830}.get(period)
        if days:
            frame = frame[frame["date"] >= (date.today() - pd.Timedelta(days=days))]
    frame = frame.sort_values("date")
    total = len(frame)
    sliced = frame.iloc[offset:offset + limit]
    records = [PriceRecord(**row) for row in sliced.to_dict(orient="records")]
    all_frame, _ = load_history(stock.symbol)
    all_dates = pd.to_datetime(all_frame["date"]).dt.date if not all_frame.empty else []
    updated = metadata.get("downloaded_at")
    return HistoryOut(symbol=stock.symbol, company_name=stock.company_name, yahoo_ticker=stock.yahoo_ticker, exchange=stock.exchange, data_start_date=min(all_dates) if len(all_dates) else None, data_end_date=max(all_dates) if len(all_dates) else None, last_updated=datetime.fromisoformat(updated) if updated else None, source=metadata.get("source"), price_policy=metadata.get("price_policy", "Raw OHLC/Close and adjusted close are separate."), total_records=total, offset=offset, limit=limit, records=records)


@protected_router.get("/stocks/{symbol}/latest")
def latest(symbol: str):
    result = history(symbol, limit=1, offset=0)
    if not result.records:
        raise HTTPException(status_code=404, detail="No historical price data available")
    record = result.records[-1]
    return {"symbol": result.symbol, "company_name": result.company_name, "yahoo_ticker": result.yahoo_ticker, "exchange": result.exchange, "last_updated": result.last_updated, "price": record}


@protected_router.get("/stocks/{symbol}/historical-price", response_model=HistoricalPriceOut)
def historical_price(symbol: str, requested_date: date = Query(..., alias="date")):
    stock = _stock_or_404(symbol)
    if requested_date > datetime.now(MARKET_TZ).date():
        raise HTTPException(status_code=422, detail="Transaction date cannot be in the future")
    frame, metadata = load_history(stock.symbol)
    if metadata.get("source") == "Synthetic demo data" and not DEMO_MODE:
        frame = frame.iloc[0:0]
    if not frame.empty:
        frame["date"] = pd.to_datetime(frame["date"]).dt.date
        frame = frame[frame["date"] == requested_date]
    # A transaction must use the selected trading session, never a silently substituted date.
    # Refresh only when this exact date is not cached.
    if frame.empty:
        if not (metadata.get("source") == "Synthetic demo data" and DEMO_MODE):
            try:
                end = requested_date + pd.Timedelta(days=1)
                downloaded = fetch_ticker_history(stock.yahoo_ticker, start=str(requested_date), end=str(end))
                if downloaded is not None and not downloaded.empty:
                    _, _ = save_history(stock.symbol, downloaded)
                cached, metadata = load_history(stock.symbol)
                if metadata.get("source") == "Synthetic demo data" and not DEMO_MODE:
                    raise HTTPException(status_code=502, detail="Yahoo Finance did not provide a verified market price for the selected date")
                if not cached.empty:
                    cached["date"] = pd.to_datetime(cached["date"]).dt.date
                    frame = cached[cached["date"] == requested_date]
            except Exception as exc:
                raise HTTPException(status_code=502, detail="Could not retrieve market data for the selected date") from exc
    if frame.empty:
        raise HTTPException(status_code=404, detail="No market price is available for this date. Choose a trading day with available data.")
    row = frame.sort_values("date").iloc[-1]
    price = float(row["close"])
    if not pd.notna(price) or price <= 0:
        raise HTTPException(status_code=404, detail="No valid closing price is available for this date")
    updated = metadata.get("downloaded_at")
    fetched = datetime.fromisoformat(updated) if updated else datetime.now(timezone.utc)
    return HistoricalPriceOut(symbol=stock.symbol, requested_date=requested_date, price_date=requested_date,
                              price=price, price_type="close", source=metadata.get("source", "Yahoo Finance"), fetched_at=fetched)


@protected_router.post("/download/{symbol}")
def download(symbol: str, request: DownloadRequest):
    stock = _stock_or_404(symbol)
    if request.period not in VALID_PERIODS:
        raise HTTPException(status_code=422, detail="Unsupported period")
    result = download_stock(stock, period=request.period, refresh=request.refresh)
    return result


@protected_router.post("/download/bulk")
def download_many(request: BulkDownloadRequest):
    symbols = [s.strip().upper() for s in request.symbols] or [s.symbol for s in load_stocks().values() if s.active]
    if request.period not in VALID_PERIODS:
        raise HTTPException(status_code=422, detail="Unsupported period")
    stock_map = load_stocks()
    unknown = sorted(set(symbols) - set(stock_map))
    if unknown:
        raise HTTPException(status_code=422, detail=f"Unknown supported symbols: {', '.join(unknown)}")
    selected = [stock_map[symbol] for symbol in dict.fromkeys(symbols) if stock_map[symbol].active]
    return {"results": download_bulk(selected, period=request.period, refresh=request.refresh)}


@protected_router.get("/data/status")
def status():
    values = []
    for stock in load_stocks().values():
        frame, metadata = load_history(stock.symbol)
        values.append({"symbol": stock.symbol, "company_name": stock.company_name, "available": not frame.empty, "records": len(frame), "start_date": str(frame["date"].min().date()) if not frame.empty else None, "end_date": str(frame["date"].max().date()) if not frame.empty else None, "last_updated": metadata.get("downloaded_at")})
    return {"stocks": values, "available_count": sum(1 for value in values if value["available"])}


@protected_router.get("/series/{series}/history", response_model=SeriesHistoryOut)
def series_history(series: str, period: str = Query("1y")):
    key = series.strip().lower()
    if key not in {"sensex", "gsec10y"}:
        raise HTTPException(status_code=404, detail="Supported series are sensex and gsec10y")
    if period not in VALID_PERIODS:
        raise HTTPException(status_code=422, detail=f"period must be one of {sorted(VALID_PERIODS)}")
    if key == "gsec10y":
        try:
            stored_records, metadata = get_gsec10y_history()
            records = [SeriesRecord(date=observation_date, value=value) for observation_date, value in stored_records]
        except Exception as exc:
            if not RISK_FREE_ANNUAL_RATE.strip():
                raise HTTPException(status_code=502, detail="Could not load the 10-year G-Sec yield from RBI WSS") from exc
            try:
                fallback_rate = float(RISK_FREE_ANNUAL_RATE)
            except ValueError as invalid:
                raise HTTPException(status_code=503, detail="Configured risk-free rate is invalid") from invalid
            return SeriesHistoryOut(series=key, yahoo_ticker=None, source="configured fallback", last_updated=None,
                                    records=[SeriesRecord(date=date.today(), value=fallback_rate)])
        if period != "max" and records:
            days = {"1mo": 31, "3mo": 93, "6mo": 186, "1y": 366, "2y": 732, "5y": 1830}.get(period)
            if days:
                cutoff = date.today() - pd.Timedelta(days=days)
                records = [record for record in records if record.date >= cutoff]
        fetched_at = metadata.get("fetched_at")
        return SeriesHistoryOut(series=key, yahoo_ticker=None, source=metadata.get("source", RBI_GSEC_SOURCE),
                                last_updated=datetime.fromisoformat(fetched_at) if fetched_at else None, records=records)

    ticker = MARKET_SERIES.get(key)
    frame, metadata = load_history(key)
    if frame.empty:
        try:
            downloaded = fetch_ticker_history(ticker, period=period)
            _, count = save_history(key, downloaded)
            if count == 0:
                raise ValueError("Yahoo Finance returned no observations")
            frame, metadata = load_history(key)
        except Exception as exc:
            if key == "gsec10y" and RISK_FREE_ANNUAL_RATE.strip():
                try:
                    current_rate = float(RISK_FREE_ANNUAL_RATE)
                except ValueError as invalid:
                    raise HTTPException(status_code=503, detail="Configured risk-free rate is invalid") from invalid
                return SeriesHistoryOut(series=key, yahoo_ticker=None, source="configured fallback", last_updated=None,
                                        records=[SeriesRecord(date=date.today(), value=current_rate)])
            raise HTTPException(status_code=502, detail=f"Could not load {key} series from Yahoo Finance") from exc
    records = [SeriesRecord(date=row.date, value=float(row.close)) for row in frame.itertuples() if pd.notna(row.close)]
    if period != "max" and records:
        days = {"1mo": 31, "3mo": 93, "6mo": 186, "1y": 366, "2y": 732, "5y": 1830}.get(period)
        if days:
            cutoff = date.today() - pd.Timedelta(days=days)
            records = [record for record in records if record.date >= cutoff]
    updated = metadata.get("downloaded_at")
    return SeriesHistoryOut(series=key, yahoo_ticker=ticker, source=metadata.get("source", "Yahoo Finance"),
                            last_updated=datetime.fromisoformat(updated) if updated else None, records=records)


@protected_router.get("/series/gsec10y/latest")
def latest_gsec10y():
    result = series_history("gsec10y", period="1y")
    if not result.records:
        raise HTTPException(status_code=404, detail="No 10-year G-Sec yield is available")
    current = result.records[-1]
    value = current.value / 100 if current.value > 1 else current.value
    return {"series": result.series, "value": value, "quoted_value": current.value,
            "unit": "annual_rate_decimal", "source": result.source, "yahoo_ticker": result.yahoo_ticker,
            "as_of": current.date, "last_updated": result.last_updated}
