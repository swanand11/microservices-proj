package com.portfolens.analytics.service;

import com.portfolens.analytics.entity.AnalyticsTransaction;
import com.portfolens.analytics.entity.PortfolioAnalyticsSnapshot;
import com.portfolens.analytics.repository.AnalyticsTransactionRepository;
import com.portfolens.analytics.repository.PortfolioAnalyticsRepository;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.TreeSet;
import java.util.LinkedHashMap;
import java.util.Collections;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class PortfolioAnalyticsService {
    private final AnalyticsTransactionRepository transactions;
    private final PortfolioAnalyticsRepository snapshots;
    private final MarketDataClient marketData;
    private final PortfolioMetricsCalculator calculator;
    private final String riskFreeFallback;

    public PortfolioAnalyticsService(AnalyticsTransactionRepository transactions, PortfolioAnalyticsRepository snapshots,
            MarketDataClient marketData, PortfolioMetricsCalculator calculator,
            @Value("${app.risk-free-annual-rate:}") String riskFreeFallback) {
        this.transactions = transactions; this.snapshots = snapshots; this.marketData = marketData;
        this.calculator = calculator; this.riskFreeFallback = riskFreeFallback;
    }

    public PortfolioMetrics calculate(UUID portfolioId) {
        List<AnalyticsTransaction> ledger = transactions.findAllByPortfolioIdOrderByTransactionDateAscRecordedAtAsc(portfolioId);
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        LocalDate windowStart = today.minusYears(1);
        if (ledger.isEmpty()) return save(calculator.calculate(portfolioId, List.of(), riskFreeFallbackValueOrZero()));

        try {
            Map<String, TreeMap<LocalDate, Double>> pricesBySymbol = new HashMap<>();
            for (String symbol : ledger.stream().map(AnalyticsTransaction::getSymbol).distinct().toList()) {
                TreeMap<LocalDate, Double> prices = new TreeMap<>();
                for (MarketDataClient.StockPrice price : marketData.stockHistory(symbol)) {
                    Double value = price.adjustedClose() == null ? price.close() : price.adjustedClose();
                    if (price.date() != null && value != null && value > 0) prices.put(price.date(), value);
                }
                pricesBySymbol.put(symbol, prices);
            }
            TreeMap<LocalDate, Double> benchmark = new TreeMap<>();
            for (MarketDataClient.SeriesPoint point : marketData.seriesHistory("sensex")) {
                if (point.date() != null && point.value() > 0) benchmark.put(point.date(), point.value());
            }
            double riskFree = marketData.currentRiskFreeRate(riskFreeFallback);
            List<DailyReturns> returns = buildReturns(ledger, pricesBySymbol, benchmark, windowStart, today);
            return save(calculator.calculate(portfolioId, returns, riskFree));
        } catch (RuntimeException failure) {
            return save(new PortfolioMetrics(portfolioId, "DATA_UNAVAILABLE", "BSE_SENSEX", windowStart, today,
                    0, null, null, null, null, null,
                    "Required stock, Sensex, or G-Sec market data is unavailable. " + safeMessage(failure), Instant.now()));
        }
    }

    public PortfolioAnalysis analyze(UUID portfolioId) { return analyze(portfolioId,5); }
    public PortfolioAnalysis analyze(UUID portfolioId,int years) {
        var ledger = transactions.findAllByPortfolioIdOrderByTransactionDateAscRecordedAtAsc(portfolioId);
        if (ledger.isEmpty()) return unavailable("Add transactions and load historical market data to calculate portfolio analytics.");
        LocalDate today = LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));
        int selectedYears=years==1||years==3?years:5;
        LocalDate start = today.minusYears(selectedYears);
        try {
            var symbols = ledger.stream().map(AnalyticsTransaction::getSymbol).distinct().sorted().toList();
            Map<String, TreeMap<LocalDate, Double>> prices = new LinkedHashMap<>();
            for (String symbol : symbols) {
                var series = new TreeMap<LocalDate, Double>();
                for (var point : marketData.stockHistory(symbol)) if (point.date() != null && point.close() != null && point.close() > 0) series.put(point.date(), point.close());
                prices.put(symbol, series);
            }
            var meta = new HashMap<String, String>();
            for (var item : marketData.stockMetadata()) meta.put(item.symbol(), item.sector() == null || item.sector().isBlank() ? "Unknown" : item.sector());
            var calendar = new TreeSet<LocalDate>();
            prices.values().forEach(series -> calendar.addAll(series.subMap(start, true, today, true).keySet()));
            if (calendar.size() < 2) return unavailable("At least two observed market sessions are needed for analysis.");

            Map<String, Double> quantity = new HashMap<>();
            Map<String, Double> currentValues = new LinkedHashMap<>();
            Map<String, List<Double>> assetReturns = new LinkedHashMap<>();
            symbols.forEach(s -> assetReturns.put(s, new ArrayList<>()));
            var portfolioHistory = new ArrayList<PortfolioAnalysis.ValuePoint>();
            var dates = new ArrayList<LocalDate>();
            var dailyPortfolioReturns = new ArrayList<Double>();
            var portfolioReturnsByDate = new HashMap<LocalDate,Double>();
            var dailyBenchmarkReturns = new HashMap<LocalDate, Double>();
            var benchmarkPrices = new TreeMap<LocalDate, Double>();
            for (var point : marketData.seriesHistory("sensex")) if (point.date() != null && point.value() > 0) benchmarkPrices.put(point.date(), point.value());

            int txIndex = 0;
            Double previousValue = null;
            LocalDate previousDate = null;
            var previousAssetPrices = new HashMap<String, Double>();
            double pendingCashFlow = 0;
            for (LocalDate day : calendar) {
                while (txIndex < ledger.size() && !ledger.get(txIndex).getTransactionDate().atZone(ZoneOffset.UTC).toLocalDate().isAfter(day)) {
                    var tx = ledger.get(txIndex++);
                    quantity.merge(tx.getSymbol(), ("BUY".equals(tx.getTransactionType()) ? 1d : -1d) * tx.getQuantity().doubleValue(), Double::sum);
                    pendingCashFlow += ("BUY".equals(tx.getTransactionType()) ? 1d : -1d) * tx.getQuantity().doubleValue() * tx.getPrice().doubleValue();
                }
                double value = 0; boolean complete = true;
                for (String symbol : symbols) {
                    double q = quantity.getOrDefault(symbol, 0d);
                    if (Math.abs(q) < 1e-10) continue;
                    var found = prices.get(symbol).floorEntry(day);
                    if (found == null) { complete = false; break; }
                    value += q * found.getValue();
                }
                if (!complete || value <= 0) continue;
                dates.add(day); portfolioHistory.add(new PortfolioAnalysis.ValuePoint(day, value));
                if (previousValue != null && previousValue > 0) {
                    double r = (value - previousValue - pendingCashFlow) / previousValue;
                    if (Double.isFinite(r)) { dailyPortfolioReturns.add(r); portfolioReturnsByDate.put(day,r); } else dailyPortfolioReturns.add(Double.NaN);
                }
                if (previousDate != null) {
                    for (String symbol : symbols) {
                        var found = prices.get(symbol).floorEntry(day);
                        if (found == null) continue;
                        Double before = previousAssetPrices.get(symbol);
                        if (before != null && before > 0) assetReturns.get(symbol).add(found.getValue() / before - 1d);
                    }
                    var b0 = benchmarkPrices.floorEntry(previousDate); var b1 = benchmarkPrices.floorEntry(day);
                    if (b0 != null && b1 != null && b0.getValue() > 0) dailyBenchmarkReturns.put(day, b1.getValue() / b0.getValue() - 1d);
                }
                for (String symbol : symbols) { var found = prices.get(symbol).floorEntry(day); if (found != null) previousAssetPrices.put(symbol, found.getValue()); }
                pendingCashFlow=0; previousValue = value; previousDate = day;
            }
            if (portfolioHistory.size() < 2) return unavailable("The transaction history does not overlap sufficiently with available market prices.");
            var latestPrices = new HashMap<String, Double>();
            for (String symbol : symbols) { var row = prices.get(symbol).floorEntry(today); if (row != null) latestPrices.put(symbol,row.getValue()); }
            var currentQuantity = new HashMap<String,Double>();
            for(var tx:ledger) if(!tx.getTransactionDate().atZone(ZoneOffset.UTC).toLocalDate().isAfter(today)) currentQuantity.merge(tx.getSymbol(),("BUY".equals(tx.getTransactionType())?1d:-1d)*tx.getQuantity().doubleValue(),Double::sum);
            double totalCurrent = 0;
            for (String symbol : symbols) { double q=currentQuantity.getOrDefault(symbol,0d); totalCurrent += q * latestPrices.getOrDefault(symbol,0d); }
            var weights = new LinkedHashMap<String, Double>();
            for (String symbol : symbols) { double w=totalCurrent>0?currentQuantity.getOrDefault(symbol,0d)*latestPrices.getOrDefault(symbol,0d)/totalCurrent:0; if (w>0) weights.put(symbol,w); }

            // Use complete, aligned daily returns for covariance and MPT inputs.
            var alignedDates = new ArrayList<LocalDate>();
            var aligned = new LinkedHashMap<String,List<Double>>(); weights.keySet().forEach(s -> aligned.put(s,new ArrayList<>()));
            for (int i=1;i<dates.size();i++) {
                LocalDate d=dates.get(i); boolean ok=true;
                for(String symbol:weights.keySet()) { var a=prices.get(symbol).floorEntry(dates.get(i-1)); var b=prices.get(symbol).floorEntry(d); if(a==null||b==null||a.getValue()<=0){ok=false;break;} }
                if(!ok) continue;
                alignedDates.add(d);
                for(String symbol:weights.keySet()){var a=prices.get(symbol).floorEntry(dates.get(i-1));var b=prices.get(symbol).floorEntry(d);aligned.get(symbol).add(b.getValue()/a.getValue()-1d);}
            }
            int n=alignedDates.size(), k=weights.size();
            double[][] cov=new double[k][k]; double[] means=new double[k]; var assetNames=new ArrayList<>(weights.keySet());
            for(int i=0;i<k;i++) means[i]=mean(aligned.get(assetNames.get(i)))*252;
            for(int i=0;i<k;i++)for(int j=0;j<k;j++)cov[i][j]=sampleCov(aligned.get(assetNames.get(i)),aligned.get(assetNames.get(j)))*252;
            double[] currentW=assetNames.stream().mapToDouble(weights::get).toArray();
            double currentVar=portfolioVariance(currentW,cov), currentVol=Math.sqrt(Math.max(0,currentVar));
            double riskFree=marketData.currentRiskFreeRate(riskFreeFallback);
            var minW=optimize(means,cov,-1d,1200); var frontier=new ArrayList<PortfolioAnalysis.FrontierPoint>();
            double maxSharpe=Double.NEGATIVE_INFINITY; double[] maxW=currentW.clone();
            for(int step=0;step<32;step++) { double lambda=Math.pow(10,-3+step*0.22); double[] w=optimize(means,cov,lambda,1000); double vol=Math.sqrt(Math.max(0,portfolioVariance(w,cov))); double ret=dot(means,w); frontier.add(new PortfolioAnalysis.FrontierPoint(vol,ret,"efficient")); double sharpe=vol>0?(ret-riskFree)/vol:Double.NEGATIVE_INFINITY; if(sharpe>maxSharpe){maxSharpe=sharpe;maxW=w;} }
            frontier.add(new PortfolioAnalysis.FrontierPoint(currentVol,dot(means,currentW),"current"));
            frontier.add(new PortfolioAnalysis.FrontierPoint(Math.sqrt(Math.max(0,portfolioVariance(minW,cov))),dot(means,minW),"minimum-variance"));
            frontier.add(new PortfolioAnalysis.FrontierPoint(Math.sqrt(Math.max(0,portfolioVariance(maxW,cov))),dot(means,maxW),"maximum-sharpe"));
            var currentMap=allocation(assetNames,currentW); var minimumMap=allocation(assetNames,minW); var maxMap=allocation(assetNames,maxW);
            var correlation=new LinkedHashMap<String,Map<String,Double>>();
            for(int i=0;i<k;i++){var row=new LinkedHashMap<String,Double>();for(int j=0;j<k;j++){double den=Math.sqrt(Math.max(0,cov[i][i]*cov[j][j]));row.put(assetNames.get(j),den==0?null:cov[i][j]/den);}correlation.put(assetNames.get(i),row);}
            var covariance=new LinkedHashMap<String,Map<String,Double>>();
            for(int i=0;i<k;i++){var row=new LinkedHashMap<String,Double>();for(int j=0;j<k;j++)row.put(assetNames.get(j),cov[i][j]);covariance.put(assetNames.get(i),row);}
            var contribution=new LinkedHashMap<String,Double>(); double marginalTotal=0;
            for(int i=0;i<k;i++){double c=currentW[i]*multiply(cov,currentW)[i];contribution.put(assetNames.get(i),c);marginalTotal+=c;}
            if(marginalTotal>0){double totalRisk=marginalTotal;contribution.replaceAll((s,v)->v/totalRisk);}
            var sectors=new LinkedHashMap<String,Double>();for(String sym:weights.keySet())sectors.merge(meta.getOrDefault(sym,"Unknown"),weights.get(sym),Double::sum);
            var minSectors=sectorAllocation(assetNames,minW,meta);var maxSectors=sectorAllocation(assetNames,maxW,meta);
            var returns=dailyPortfolioReturns.stream().filter(Double::isFinite).toList();
            var portfolioPerformance=new ArrayList<PortfolioAnalysis.ValuePoint>();var benchmarkPerformance=new ArrayList<PortfolioAnalysis.ValuePoint>();double portfolioIndex=100,benchmarkIndex=100;boolean indexStarted=false;
            for(var entry:portfolioReturnsByDate.entrySet().stream().sorted(Map.Entry.comparingByKey()).toList()){Double br=dailyBenchmarkReturns.get(entry.getKey());if(br==null||!Double.isFinite(entry.getValue()))continue;if(!indexStarted){portfolioPerformance.add(new PortfolioAnalysis.ValuePoint(entry.getKey(),portfolioIndex));benchmarkPerformance.add(new PortfolioAnalysis.ValuePoint(entry.getKey(),benchmarkIndex));indexStarted=true;}portfolioIndex*=1+entry.getValue();benchmarkIndex*=1+br;portfolioPerformance.add(new PortfolioAnalysis.ValuePoint(entry.getKey(),portfolioIndex));benchmarkPerformance.add(new PortfolioAnalysis.ValuePoint(entry.getKey(),benchmarkIndex));}
            var insights=new ArrayList<String>(); if(weights.size()>0&&weights.values().stream().mapToDouble(Double::doubleValue).max().orElse(0)>.35) insights.add("One holding represents more than 35% of current portfolio value."); if(weights.size()>1&&correlation.values().stream().flatMap(m->m.values().stream()).filter(java.util.Objects::nonNull).anyMatch(c->c>.8)) insights.add("At least two holdings have historical correlation above 0.80."); if(sectors.values().stream().mapToDouble(Double::doubleValue).max().orElse(0)>.5) insights.add("More than half of portfolio value is in one sector; sector labels come from the supported stock catalog."); if(currentVol>0&&Math.sqrt(Math.max(0,portfolioVariance(minW,cov)))<currentVol) insights.add("The long-only minimum-variance allocation has lower estimated historical volatility under the same sample inputs.");
            var drawdowns=new ArrayList<PortfolioAnalysis.ValuePoint>(); double wealth=100,peak=100,maxDd=0; drawdowns.add(new PortfolioAnalysis.ValuePoint(portfolioHistory.get(0).date(),0)); for(int i=1;i<portfolioHistory.size();i++){Double r=portfolioReturnsByDate.get(portfolioHistory.get(i).date());if(r!=null&&Double.isFinite(r))wealth*=1+r;peak=Math.max(peak,wealth);double dd=peak>0?wealth/peak-1:0;maxDd=Math.min(maxDd,dd);drawdowns.add(new PortfolioAnalysis.ValuePoint(portfolioHistory.get(i).date(),dd));}
            double dailySd=sd(returns), dailyMean=mean(returns), downside=Math.sqrt(returns.stream().mapToDouble(r->Math.pow(Math.min(0,r),2)).average().orElse(0)); double rfDaily=Math.pow(1+riskFree,1d/252)-1;
            var returnEntries=portfolioReturnsByDate.entrySet().stream().sorted(Map.Entry.comparingByKey()).toList();var rollingVolatility=new ArrayList<PortfolioAnalysis.ValuePoint>(); for(int i=19;i<returnEntries.size();i++){double rollingSd=sd(returnEntries.subList(i-19,i+1).stream().map(Map.Entry::getValue).toList());if(Double.isFinite(rollingSd))rollingVolatility.add(new PortfolioAnalysis.ValuePoint(returnEntries.get(i).getKey(),rollingSd*Math.sqrt(252)));}
            List<Double> sorted=returns.stream().sorted().toList(); Double var95=sorted.size()>=30?-quantile(sorted,.05):null; Double cvar=sorted.size()>=30?-sorted.stream().filter(r->r<=quantile(sorted,.05)).mapToDouble(Double::doubleValue).average().orElse(Double.NaN):null;
            Double beta=null; var paired=portfolioReturnsByDate.keySet().stream().filter(dailyBenchmarkReturns::containsKey).sorted().toList(); if(paired.size()>=30){double[] pr=paired.stream().mapToDouble(portfolioReturnsByDate::get).toArray(); double[] br=paired.stream().mapToDouble(dailyBenchmarkReturns::get).toArray();beta=sampleCov(pr,br)==0?null:sampleCov(pr,br)/sampleVariance(br);}
            var unavailable=new ArrayList<String>(); if(returns.size()<30) unavailable.add("Risk ratios and VaR require at least 30 daily portfolio returns."); if(beta==null)unavailable.add("Beta requires at least 30 aligned Sensex and portfolio returns."); if(k<2)unavailable.add("Correlation and multi-asset frontier interpretation require at least two current holdings.");
            double hhi=weights.values().stream().mapToDouble(w->w*w).sum();
            double topFive=weights.values().stream().mapToDouble(Double::doubleValue).boxed().sorted(Collections.reverseOrder()).limit(5).mapToDouble(Double::doubleValue).sum();
            return new PortfolioAnalysis(returns.size()>=30?"READY":"INSUFFICIENT_DATA","Daily simple returns; 252 trading days/year; 20-session rolling volatility; raw Yahoo Close; risk-free rate is the latest available annual RBI 10-year G-Sec yield (or configured fallback); no short sales; weights sum to 100%; diversification score = 1 − HHI; historical estimates are not forecasts.",portfolioHistory.get(0).date(),portfolioHistory.get(portfolioHistory.size()-1).date(),returns.size(),dailySd>0?dailySd:null,dailySd>0?dailySd*Math.sqrt(252):null,beta,dailySd>0?Math.sqrt(252)*(dailyMean-rfDaily)/dailySd:null,downside>0?Math.sqrt(252)*(dailyMean-rfDaily)/downside:null,maxDd,var95,cvar,dot(means,currentW),currentVol,Math.sqrt(Math.max(0,portfolioVariance(minW,cov))),maxSharpe==Double.NEGATIVE_INFINITY?null:maxSharpe,riskFree,k>1?1-hhi:null,hhi,topFive,portfolioHistory,portfolioPerformance,benchmarkPerformance,drawdowns,rollingVolatility,frontier,currentMap,minimumMap,maxMap,covariance,correlation,contribution,sectors,minSectors,maxSectors,insights,unavailable);
        } catch (RuntimeException failure) { return unavailable("Market data is unavailable for this analysis window: "+safeMessage(failure)); }
    }

    private PortfolioAnalysis unavailable(String message) { return new PortfolioAnalysis("INSUFFICIENT_DATA","Daily simple returns; 252 trading days/year; raw Yahoo Close.",null,null,0,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,List.of(),List.of(),List.of(),List.of(),List.of(),List.of(),Map.of(),Map.of(),Map.of(),Map.of(),Map.of(),Map.of(),Map.of(),Map.of(),Map.of(),List.of(),List.of(message)); }
    private double mean(List<Double> x){return x.stream().filter(Double::isFinite).mapToDouble(Double::doubleValue).average().orElse(0);}
    private double sampleVariance(List<Double> x){double m=mean(x);return x.size()<2?0:x.stream().mapToDouble(v->Math.pow(v-m,2)).sum()/(x.size()-1);}
    private double sampleVariance(double[] x){double m=java.util.Arrays.stream(x).average().orElse(0);if(x.length<2)return 0;double s=0;for(double v:x)s+=(v-m)*(v-m);return s/(x.length-1);}
    private double sampleCov(List<Double>a,List<Double>b){int n=Math.min(a.size(),b.size());if(n<2)return 0;double ma=mean(a.subList(0,n)),mb=mean(b.subList(0,n)),s=0;for(int i=0;i<n;i++)s+=(a.get(i)-ma)*(b.get(i)-mb);return s/(n-1);}
    private double sampleCov(double[]a,double[]b){int n=Math.min(a.length,b.length);if(n<2)return 0;double ma=java.util.Arrays.stream(a).average().orElse(0),mb=java.util.Arrays.stream(b).average().orElse(0),s=0;for(int i=0;i<n;i++)s+=(a[i]-ma)*(b[i]-mb);return s/(n-1);}
    private double sd(List<Double>x){return Math.sqrt(Math.max(0,sampleVariance(x)));}
    private double quantile(List<Double>x,double q){if(x.isEmpty())return Double.NaN;return x.get(Math.max(0,Math.min(x.size()-1,(int)Math.floor(q*(x.size()-1)))));}
    private double[] optimize(double[]mu,double[][]cov,double lambda,int iterations){int n=mu.length;double[]w=new double[n];java.util.Arrays.fill(w,1d/n);double lipschitz=0;for(double[]row:cov)for(double v:row)lipschitz+=Math.abs(v);boolean minVariance=lambda<0;double riskWeight=Math.abs(lambda);double step=1d/Math.max(1e-6,2*Math.max(riskWeight,0.01)*lipschitz);for(int t=0;t<iterations;t++){double[]cw=multiply(cov,w),candidate=new double[n];for(int i=0;i<n;i++)candidate[i]=w[i]+step*((minVariance?0:mu[i])-2*(minVariance?1:riskWeight)*cw[i]);w=projectSimplex(candidate);}return w;}
    private double[] projectSimplex(double[]v){double[]u=v.clone();java.util.Arrays.sort(u);double sum=0,theta=0;for(int j=u.length-1;j>=0;j--){sum+=u[j];double t=(sum-1)/(u.length-j);if(j==0||u[j-1]<=t){theta=t;break;}}for(int i=0;i<v.length;i++)v[i]=Math.max(0,v[i]-theta);return v;}
    private double[] multiply(double[][]a,double[]x){double[]out=new double[x.length];for(int i=0;i<x.length;i++)for(int j=0;j<x.length;j++)out[i]+=a[i][j]*x[j];return out;}
    private double portfolioVariance(double[]w,double[][]c){return dot(w,multiply(c,w));}
    private double dot(double[]a,double[]b){double x=0;for(int i=0;i<Math.min(a.length,b.length);i++)x+=a[i]*b[i];return x;}
    private Map<String,Double> allocation(List<String>names,double[]weights){var out=new LinkedHashMap<String,Double>();for(int i=0;i<names.size();i++)if(weights[i]>1e-5)out.put(names.get(i),weights[i]);return out;}
    private Map<String,Double> sectorAllocation(List<String>names,double[]weights,Map<String,String>sectorBySymbol){var out=new LinkedHashMap<String,Double>();for(int i=0;i<names.size();i++)if(weights[i]>1e-5)out.merge(sectorBySymbol.getOrDefault(names.get(i),"Unknown"),weights[i],Double::sum);return out;}

    private List<DailyReturns> buildReturns(List<AnalyticsTransaction> ledger,
            Map<String, TreeMap<LocalDate, Double>> pricesBySymbol, TreeMap<LocalDate, Double> benchmark,
            LocalDate windowStart, LocalDate today) {
        List<DailyReturns> result = new ArrayList<>();
        Map<String, Double> quantities = new HashMap<>();
        int txIndex = 0;
        Double previousPortfolioValue = null;
        Double previousBenchmarkValue = null;
        double pendingCashFlow = 0.0;
        for (LocalDate date : benchmark.subMap(windowStart, true, today, true).keySet()) {
            while (txIndex < ledger.size() && !ledger.get(txIndex).getTransactionDate().atZone(ZoneOffset.UTC).toLocalDate().isAfter(date)) {
                AnalyticsTransaction transaction = ledger.get(txIndex++);
                double direction = "BUY".equals(transaction.getTransactionType()) ? 1.0 : -1.0;
                double quantity = transaction.getQuantity().doubleValue();
                double notional = quantity * transaction.getPrice().doubleValue();
                quantities.merge(transaction.getSymbol(), direction * quantity, Double::sum);
                pendingCashFlow += direction * notional;
            }

            double portfolioValue = 0.0;
            boolean complete = true;
            for (var holding : quantities.entrySet()) {
                if (Math.abs(holding.getValue()) < 1e-10) continue;
                TreeMap<LocalDate, Double> priceSeries = pricesBySymbol.get(holding.getKey());
                Map.Entry<LocalDate, Double> price = priceSeries == null ? null : priceSeries.floorEntry(date);
                if (price == null) { complete = false; break; }
                portfolioValue += holding.getValue() * price.getValue();
            }
            Double benchmarkValue = benchmark.get(date);
            if (!complete || benchmarkValue == null || portfolioValue <= 0) continue;
            if (previousPortfolioValue != null && previousBenchmarkValue != null && previousPortfolioValue > 0) {
                double portfolioReturn = (portfolioValue - previousPortfolioValue - pendingCashFlow) / previousPortfolioValue;
                double benchmarkReturn = benchmarkValue / previousBenchmarkValue - 1.0;
                if (Double.isFinite(portfolioReturn) && Double.isFinite(benchmarkReturn)) result.add(new DailyReturns(date, portfolioReturn, benchmarkReturn));
            }
            previousPortfolioValue = portfolioValue;
            previousBenchmarkValue = benchmarkValue;
            pendingCashFlow = 0.0;
        }
        return result;
    }

    private PortfolioMetrics save(PortfolioMetrics metrics) {
        snapshots.save(new PortfolioAnalyticsSnapshot(metrics));
        return metrics;
    }
    private double riskFreeFallbackValueOrZero() {
        if (riskFreeFallback == null || riskFreeFallback.isBlank()) return 0.0;
        double value = Double.parseDouble(riskFreeFallback);
        return value > 1.0 ? value / 100.0 : value;
    }
    private String safeMessage(RuntimeException failure) {
        String message = failure.getMessage();
        if (message == null || message.isBlank()) return failure.getClass().getSimpleName();
        return message.length() > 250 ? message.substring(0, 250) : message;
    }
}
