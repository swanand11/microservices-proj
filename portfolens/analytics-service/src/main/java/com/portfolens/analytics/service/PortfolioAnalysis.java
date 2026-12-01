package com.portfolens.analytics.service;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

public record PortfolioAnalysis(String status, String methodology, LocalDate windowStart, LocalDate windowEnd,
        int observations, Double portfolioVolatility, Double annualizedVolatility, Double beta, Double sharpe,
        Double sortino, Double maxDrawdown, Double valueAtRisk95, Double conditionalValueAtRisk95,
        Double expectedAnnualReturn, Double currentPortfolioVolatility, Double minimumVarianceVolatility,
        Double maximumSharpe, Double riskFreeAnnualRate, Double diversificationScore, Double hhi, Double topFiveConcentration, List<ValuePoint> portfolioHistory,
        List<ValuePoint> portfolioPerformance, List<ValuePoint> benchmarkPerformance,
        List<ValuePoint> drawdownHistory, List<ValuePoint> rollingVolatility, List<FrontierPoint> efficientFrontier,
        Map<String, Double> currentWeights, Map<String, Double> minimumVarianceWeights,
        Map<String, Double> maximumSharpeWeights, Map<String, Map<String, Double>> covariance, Map<String, Map<String, Double>> correlation,
        Map<String, Double> riskContributions, Map<String, Double> sectorWeights,
        Map<String, Double> minimumVarianceSectorWeights, Map<String, Double> maximumSharpeSectorWeights,
        List<String> insights, List<String> unavailableMetrics) {
    public record ValuePoint(LocalDate date, double value) {}
    public record FrontierPoint(double annualizedVolatility, double annualizedReturn, String kind) {}
}
