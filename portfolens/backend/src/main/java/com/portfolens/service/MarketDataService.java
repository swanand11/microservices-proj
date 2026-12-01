package com.portfolens.service;

import com.portfolens.dto.MarketDtos.*;
import com.portfolens.entity.HistoricalPrice;
import com.portfolens.exception.ApiException;
import com.portfolens.repository.HistoricalPriceRepository;
import com.portfolens.repository.StockRepository;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MarketDataService {
    private final MarketDataClient client; private final HistoricalPriceRepository prices; private final StockRepository stocks; private final String syncKey; private final MarketSyncWorker worker; private final boolean demoMode;
    public MarketDataService(MarketDataClient client, HistoricalPriceRepository prices, StockRepository stocks, MarketSyncWorker worker, @Value("${app.market-data.sync-key:}") String syncKey, @Value("${app.demo-mode:false}") boolean demoMode) { this.client=client; this.prices=prices; this.stocks=stocks; this.worker=worker; this.syncKey=syncKey; this.demoMode=demoMode; }
    private com.portfolens.entity.Stock stock(String symbol) { return stocks.findBySymbolIgnoreCase(symbol).orElseThrow(()->new ApiException(HttpStatus.NOT_FOUND,"STOCK_NOT_FOUND","Stock not found")); }
    @Transactional(readOnly=true) public List<PriceResponse> history(String symbol,LocalDate start,LocalDate end) {
        return history(symbol,start,end,null);
    }
    @Transactional(readOnly=true) public List<PriceResponse> history(String symbol,LocalDate start,LocalDate end,String period) {
        var s=stock(symbol); LocalDate min=start==null?LocalDate.of(1900,1,1):start; LocalDate max=end==null?LocalDate.now():end;
        if(min.isAfter(max)) throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_DATE_RANGE","start must be on or before end");
        var stored=prices.findAllByStockSymbolOrderByTradingDateAsc(s.getSymbol()).stream().filter(p->(demoMode||!"Synthetic demo data".equalsIgnoreCase(p.getSource()))&&!p.getTradingDate().isBefore(min)&&!p.getTradingDate().isAfter(max)).map(this::response).toList();
        boolean covered=!stored.isEmpty() && (period==null||!"max".equalsIgnoreCase(period)) && (start==null||!stored.get(0).trading_date().isAfter(start)) && (end==null||!stored.get(stored.size()-1).trading_date().isBefore(end.minusDays(7)));
        if(covered && (!demoMode || stored.stream().anyMatch(p->"Synthetic demo data".equalsIgnoreCase(p.source())))) return stored;
        try {
            var remote=client.history(s.getSymbol(),start,end,period);
            if(remote==null||remote.records()==null||remote.records().isEmpty()) return stored;
            return remote.records().stream().filter(r->r.date()!=null&&r.close()!=null).map(r->new PriceResponse(s.getSymbol(),s.getCompanyName(),r.date(),r.open(),r.high(),r.low(),r.close(),r.adjustedClose()==null?r.close():r.adjustedClose(),r.volume(),remote.source()==null?"Yahoo Finance":remote.source(),remote.last_updated()==null?Instant.now():remote.last_updated())).toList();
        } catch(RuntimeException failure) { if(!stored.isEmpty())return stored; throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE,"MARKET_DATA_UNAVAILABLE","Historical market prices are temporarily unavailable"); }
    }
    @Transactional(readOnly=true) public PriceResponse latest(String symbol) { var s=stock(symbol); var stored=prices.findAllByStockSymbolOrderByTradingDateAsc(s.getSymbol()).stream().filter(p->!"Synthetic demo data".equalsIgnoreCase(p.getSource())).reduce((a,b)->b); if(stored.isPresent()&&!demoMode)return response(stored.get()); var history=history(s.getSymbol(),null,null,"max"); if(!history.isEmpty())return history.get(history.size()-1); throw new ApiException(HttpStatus.NOT_FOUND,"PRICE_NOT_FOUND","No historical prices are available"); }
    public HistoricalPriceResponse historicalPrice(String symbol, LocalDate date) {
        if (date == null || date.isAfter(LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")))) throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_TRANSACTION_DATE","Transaction date cannot be in the future");
        var s=stock(symbol);
        if (demoMode) {
            var synthetic = prices.findByStockIdAndTradingDate(s.getId(), date).filter(p -> "Synthetic demo data".equalsIgnoreCase(p.getSource()));
            if (synthetic.isPresent()) {
                var point = synthetic.get();
                return new HistoricalPriceResponse(s.getSymbol(), date, date, point.getClose(), "Close", "Synthetic demo data", point.getFetchedAt());
            }
        }
        try {
            var result=client.historicalPrice(s.getSymbol(),date);
            if(result==null || !s.getSymbol().equalsIgnoreCase(result.symbol()) || !date.equals(result.requestedDate()) || !date.equals(result.priceDate()) || result.price()==null || result.price().signum()<=0 || !"close".equalsIgnoreCase(result.priceType())) throw new ApiException(HttpStatus.BAD_GATEWAY,"MARKET_DATA_INVALID","Market data service returned an invalid reference price");
            return new HistoricalPriceResponse(s.getSymbol(),date,result.priceDate(),result.price(),"Close",result.source(),result.fetchedAt());
        } catch (org.springframework.web.client.RestClientResponseException failure) {
            if (failure.getStatusCode().value()==404) throw new ApiException(HttpStatus.NOT_FOUND,"PRICE_UNAVAILABLE","No closing price is available for the selected trading date");
            if (failure.getStatusCode().value()==422) throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_TRANSACTION_DATE","Transaction date is invalid");
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE,"MARKET_DATA_UNAVAILABLE","Historical market data is temporarily unavailable");
        } catch (ApiException failure) { throw failure; }
        catch (RuntimeException failure) { throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE,"MARKET_DATA_UNAVAILABLE","Historical market data is temporarily unavailable"); }
    }
    public SyncResult sync(String symbol,String suppliedKey) { requireKey(suppliedKey); return worker.sync(symbol); }
    public List<SyncResult> syncBulk(String suppliedKey) {
        requireKey(suppliedKey);
        return stocks.findAll().stream().filter(s->s.isActive()).map(s->{
            try { return worker.sync(s.getSymbol()); }
            catch (RuntimeException ex) { return new SyncResult(s.getSymbol(),0,null,null,null); }
        }).toList();
    }
    @Transactional(readOnly=true) public SyncStatus status(String symbol) { var s=stock(symbol); var latest=prices.findFirstByStockSymbolOrderByTradingDateDesc(s.getSymbol()).orElse(null); return new SyncStatus(s.getSymbol(),prices.countByStockSymbol(s.getSymbol()),latest==null?null:latest.getTradingDate(),latest==null?null:latest.getFetchedAt()); }
    public List<com.portfolens.dto.StockResponse> stocksList() { return stocks.findAll().stream().filter(s->s.isActive()).map(s->new com.portfolens.dto.StockResponse(s.getId(),s.getSymbol(),s.getCompanyName(),s.getExchange(),s.getBseScripCode(),s.getSector(),s.getIndustry(),s.isActive(),s.getCreatedAt())).toList(); }
    public String pythonStatus() { return client.status(); }
    private void requireKey(String supplied) { if(syncKey==null||syncKey.isBlank()||supplied==null||!java.security.MessageDigest.isEqual(syncKey.getBytes(java.nio.charset.StandardCharsets.UTF_8),supplied.getBytes(java.nio.charset.StandardCharsets.UTF_8))) throw new ApiException(HttpStatus.FORBIDDEN,"SYNC_FORBIDDEN","Market data synchronization is not enabled or the operator key is invalid"); }
    private PriceResponse response(HistoricalPrice p) { return new PriceResponse(p.getStock().getSymbol(),p.getStock().getCompanyName(),p.getTradingDate(),p.getOpen(),p.getHigh(),p.getLow(),p.getClose(),p.getAdjustedClose(),p.getVolume(),p.getSource(),p.getFetchedAt()); }
}
