package com.portfolens.analytics.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.portfolens.analytics.entity.AnalyticsTransaction;
import com.portfolens.analytics.repository.AnalyticsTransactionRepository;
import com.portfolens.analytics.repository.PortfolioAnalyticsRepository;
import com.portfolens.analytics.messaging.PortfolioTransactionRecorded;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class PortfolioAnalysisTest {
    @Test
    void producesObservedRiskSeriesAndLongOnlyAllocations() {
        var ledgerRepo=mock(AnalyticsTransactionRepository.class);
        var snapshots=mock(PortfolioAnalyticsRepository.class);
        var market=mock(MarketDataClient.class);
        UUID portfolio=UUID.randomUUID(), owner=UUID.randomUUID();
        var firstDay=LocalDate.now(ZoneId.of("Asia/Kolkata")).minusDays(70);
        var ledger=List.of(transaction(portfolio,owner,"RELIANCE",firstDay),transaction(portfolio,owner,"INFY",firstDay));
        when(ledgerRepo.findAllByPortfolioIdOrderByTransactionDateAscRecordedAtAsc(portfolio)).thenReturn(ledger);
        var dates=new ArrayList<LocalDate>(); LocalDate cursor=firstDay;
        while(dates.size()<42){if(cursor.getDayOfWeek().getValue()<=5)dates.add(cursor);cursor=cursor.plusDays(1);}
        when(market.stockHistory("RELIANCE")).thenReturn(prices(dates,100,0.006));
        when(market.stockHistory("INFY")).thenReturn(prices(dates,200,0.003));
        when(market.seriesHistory("sensex")).thenReturn(dates.stream().map(d->new MarketDataClient.SeriesPoint(d,70000+dates.indexOf(d)*20)).toList());
        when(market.stockMetadata()).thenReturn(List.of(new MarketDataClient.StockMeta("RELIANCE","Reliance","Energy"),new MarketDataClient.StockMeta("INFY","Infosys","Technology")));
        when(market.currentRiskFreeRate("7")).thenReturn(.07);
        var service=new PortfolioAnalyticsService(ledgerRepo,snapshots,market,new PortfolioMetricsCalculator(),"7");

        PortfolioAnalysis result=service.analyze(portfolio,1);
        assertEquals("READY",result.status());
        assertTrue(result.observations()>=30);
        assertFalse(result.portfolioHistory().isEmpty());
        assertFalse(result.rollingVolatility().isEmpty());
        assertEquals(2,result.covariance().size());
        assertEquals(2,result.correlation().size());
        assertEquals(35,result.efficientFrontier().size());
        for(var allocation:List.of(result.minimumVarianceWeights(),result.maximumSharpeWeights())) {
            assertTrue(allocation.values().stream().allMatch(v->v>=0));
            assertEquals(1d,allocation.values().stream().mapToDouble(Double::doubleValue).sum(),1e-5);
        }
    }

    private AnalyticsTransaction transaction(UUID portfolio,UUID owner,String symbol,LocalDate date) {
        UUID tx=UUID.randomUUID();
        return new AnalyticsTransaction(new PortfolioTransactionRecorded(tx,tx,portfolio,owner,UUID.randomUUID(),symbol,"BUY",BigDecimal.ONE,BigDecimal.valueOf(100),date.atTime(12,0).toInstant(ZoneOffset.UTC),Instant.now()));
    }
    private List<MarketDataClient.StockPrice> prices(List<LocalDate> dates,double base,double growth) {
        var result=new ArrayList<MarketDataClient.StockPrice>();
        for(int i=0;i<dates.size();i++)result.add(new MarketDataClient.StockPrice(dates.get(i),base*Math.pow(1+growth,i),base*Math.pow(1+growth,i)));
        return result;
    }
}
