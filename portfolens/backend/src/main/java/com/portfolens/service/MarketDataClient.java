package com.portfolens.service;
import com.portfolens.dto.MarketDtos.PythonHistory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
@Component
public class MarketDataClient {
    private final RestClient client;
    public MarketDataClient(RestClient marketDataRestClient) { this.client=marketDataRestClient; }
    public PythonHistory history(String symbol, int offset, int limit) {
        return client.get().uri(uri -> uri.path("/api/market/stocks/{symbol}/history").queryParam("offset",offset).queryParam("limit",limit).build(symbol)).retrieve().body(PythonHistory.class);
    }
    public PythonHistory history(String symbol, java.time.LocalDate start, java.time.LocalDate end, String period) {
        var first=historyPage(symbol,start,end,period,0);
        if(first==null||first.records()==null||first.total_records()<=first.records().size())return first;
        var all=new java.util.ArrayList<>(first.records());int offset=all.size();
        while(offset<first.total_records()&&offset<30000){var page=historyPage(symbol,start,end,period,offset);if(page==null||page.records()==null||page.records().isEmpty())break;all.addAll(page.records());offset+=page.records().size();}
        return new PythonHistory(first.symbol(),first.company_name(),first.yahoo_ticker(),first.exchange(),first.data_start_date(),first.data_end_date(),first.last_updated(),first.source(),first.price_policy(),first.total_records(),0,all.size(),all);
    }
    private PythonHistory historyPage(String symbol,java.time.LocalDate start,java.time.LocalDate end,String period,int offset){return client.get().uri(uri->{var builder=uri.path("/api/market/stocks/{symbol}/history");if(start!=null)builder.queryParam("start",start);if(end!=null)builder.queryParam("end",end);if(period!=null)builder.queryParam("period",period);builder.queryParam("limit",1500).queryParam("offset",offset);return builder.build(symbol);}).retrieve().body(PythonHistory.class);}
    public PythonHistory history(String symbol) {
        var first=history(symbol,0,1000);
        if(first==null||first.total_records()<=first.records().size()) return first;
        var records=new java.util.ArrayList<>(first.records());
        int offset=records.size();
        while(offset<first.total_records()) { var page=history(symbol,offset,1000); if(page==null||page.records()==null||page.records().isEmpty()) break; records.addAll(page.records()); offset+=page.records().size(); }
        return new PythonHistory(first.symbol(),first.company_name(),first.yahoo_ticker(),first.exchange(),first.data_start_date(),first.data_end_date(),first.last_updated(),first.source(),first.price_policy(),first.total_records(),0,records.size(),records);
    }
    public com.portfolens.dto.MarketDtos.HistoricalPrice historicalPrice(String symbol, java.time.LocalDate date) {
        return client.get().uri(uri -> uri.path("/api/market/stocks/{symbol}/historical-price").queryParam("date", date).build(symbol))
                .retrieve().body(com.portfolens.dto.MarketDtos.HistoricalPrice.class);
    }
    public String stocks() { return client.get().uri("/api/market/stocks").retrieve().body(String.class); }
    public String status() { return client.get().uri("/api/market/data/status").retrieve().body(String.class); }
    public String download(String symbol) { return client.post().uri("/api/market/download/{symbol}",symbol).body(java.util.Map.of("period","1y","refresh",true)).retrieve().body(String.class); }
}
