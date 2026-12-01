export type Point = { date: string; value: number }
export type FrontierPoint = { annualizedVolatility: number; annualizedReturn: number; kind: string }
export type PortfolioAnalysis = {
  status: string; methodology: string; windowStart: string | null; windowEnd: string | null; observations: number
  portfolioVolatility: number | null; annualizedVolatility: number | null; beta: number | null; sharpe: number | null
  sortino: number | null; maxDrawdown: number | null; valueAtRisk95: number | null; conditionalValueAtRisk95: number | null
  expectedAnnualReturn: number | null; currentPortfolioVolatility: number | null; minimumVarianceVolatility: number | null
  maximumSharpe: number | null; riskFreeAnnualRate: number | null; diversificationScore: number | null; hhi: number | null; topFiveConcentration: number | null; portfolioHistory: Point[]; portfolioPerformance: Point[]; benchmarkPerformance: Point[]; drawdownHistory: Point[]
  rollingVolatility: Point[]; efficientFrontier: FrontierPoint[]; currentWeights: Record<string, number>; minimumVarianceWeights: Record<string, number>
  maximumSharpeWeights: Record<string, number>; covariance: Record<string, Record<string, number>>; correlation: Record<string, Record<string, number | null>>
  riskContributions: Record<string, number>; sectorWeights: Record<string, number>; minimumVarianceSectorWeights: Record<string, number>; maximumSharpeSectorWeights: Record<string, number>; insights: string[]; unavailableMetrics: string[]
}
export type PortfolioChoice = { id: string; name: string }
export const percent = (v: number | null | undefined, digits = 2) => v == null || !Number.isFinite(v) ? '—' : `${(v * 100).toFixed(digits)}%`
export const money = (v: number | null | undefined) => v == null || !Number.isFinite(v) ? '—' : `₹${v.toLocaleString('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`
