import type { PortfolioChoice } from '../pages/analysisTypes'

export function PortfolioPicker({ portfolios, value, onChange }: { portfolios: PortfolioChoice[]; value: string; onChange: (value: string) => void }) {
  return <label className="analysis-picker">Portfolio<select value={value} onChange={event => onChange(event.target.value)}><option value="">Choose a portfolio</option>{portfolios.map(item => <option key={item.id} value={item.id}>{item.name}</option>)}</select></label>
}
