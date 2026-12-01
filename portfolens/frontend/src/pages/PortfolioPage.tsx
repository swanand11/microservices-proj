import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react'
import { useNavigate, useParams } from 'react-router-dom'
import { api } from '../api/client'

type Portfolio = { id: string; name: string; description: string | null; createdAt: string }
type Stock = { id: string; symbol: string; companyName: string; exchange: string; sector: string | null }
type Holding = { id: string; stockId: string; symbol: string; companyName: string; quantity: number; averageBuyPrice: number }
type Transaction = { id: string; symbol: string; companyName: string; transactionType: 'BUY' | 'SELL'; quantity: number; price: number; transactionDate: string }
type PricePreview = { symbol: string; requestedDate: string; priceDate: string; referencePrice: number; estimatedValue: number; priceType: string; source: string }
type LatestPrice = { trading_date: string }
type Analytics = { status: string; observations: number; annualizedCovariance: number | null; beta: number | null; annualizedAlpha: number | null; annualizedSharpe: number | null; riskFreeAnnualRate: number | null; message: string | null; windowStart: string | null; windowEnd: string | null }
type Workflow = { workflowId: string; status: string; resultPayload: { transactionId?: string } | null; steps: { lastError: string | null }[] }

const money = (value: number) => `₹${value.toLocaleString('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`
const errorMessage = (error: unknown, fallback: string) => {
  const message = (error as { response?: { data?: { message?: string } } })?.response?.data?.message
  if (message) return message
  if (error instanceof Error && error.message) return error.message
  return fallback
}

export function PortfolioPage() {
  const { portfolioId } = useParams()
  const navigate = useNavigate()
  const [portfolios, setPortfolios] = useState<Portfolio[]>([])
  const [portfoliosLoading, setPortfoliosLoading] = useState(true)
  const [stocks, setStocks] = useState<Stock[]>([])
  const [stocksLoading, setStocksLoading] = useState(true)
  const [stocksError, setStocksError] = useState('')
  const [holdings, setHoldings] = useState<Holding[]>([])
  const [transactions, setTransactions] = useState<Transaction[]>([])
  const [detailsLoading, setDetailsLoading] = useState(false)
  const [analytics, setAnalytics] = useState<Analytics | null>(null)
  const [analyticsError, setAnalyticsError] = useState('')
  const [analyticsLoading, setAnalyticsLoading] = useState(false)
  const [name, setName] = useState('')
  const [description, setDescription] = useState('')
  const [editingPortfolio, setEditingPortfolio] = useState(false)
  const [editName, setEditName] = useState('')
  const [editDescription, setEditDescription] = useState('')
  const [stockId, setStockId] = useState('')
  const [quantity, setQuantity] = useState('')
  const todayLocal = () => { const now = new Date(); return `${now.getFullYear()}-${String(now.getMonth()+1).padStart(2,'0')}-${String(now.getDate()).padStart(2,'0')}` }
  const [transactionDate, setTransactionDate] = useState(todayLocal())
  const [preview, setPreview] = useState<PricePreview | null>(null)
  const [previewLoading, setPreviewLoading] = useState(false)
  const [previewError, setPreviewError] = useState('')
  const [type, setType] = useState<'BUY' | 'SELL'>('BUY')
  const [busy, setBusy] = useState(false)
  const [updateBusy, setUpdateBusy] = useState(false)
  const [deleteBusy, setDeleteBusy] = useState(false)
  const [error, setError] = useState('')
  const [notice, setNotice] = useState('')
  const detailsRequest = useRef(0)
  const manualDateSelection = useRef(false)
  const latestPriceDate = useRef('')
  const idempotency = useRef<{ fingerprint: string; key: string } | null>(null)

  const activePortfolio = portfolios.find(portfolio => portfolio.id === portfolioId)
  const quantityNumber = Number(quantity)
  const priceNumber = preview?.referencePrice ?? 0
  const tradeTotal = quantityNumber > 0 && priceNumber > 0 ? quantityNumber * priceNumber : null

  const loadPortfolios = useCallback(async () => {
    setPortfoliosLoading(true)
    try {
      const { data } = await api.get<Portfolio[]>('/api/portfolios')
      setPortfolios(data)
      if (portfolioId && !data.some(portfolio => portfolio.id === portfolioId)) {
        setError('That portfolio could not be found in your account.')
        navigate('/portfolios', { replace: true })
      }
    } finally { setPortfoliosLoading(false) }
  }, [navigate, portfolioId])

  const loadDetails = useCallback(async () => {
    if (!portfolioId) return
    const requestId = ++detailsRequest.current
    setDetailsLoading(true)
    try {
      const [holdingResponse, transactionResponse] = await Promise.all([
        api.get<Holding[]>(`/api/portfolios/${portfolioId}/holdings`),
        api.get<Transaction[]>(`/api/portfolios/${portfolioId}/transactions`),
      ])
      if (requestId === detailsRequest.current) {
        setHoldings(holdingResponse.data)
        setTransactions(transactionResponse.data)
      }
    } finally {
      if (requestId === detailsRequest.current) setDetailsLoading(false)
    }
  }, [portfolioId])

  useEffect(() => {
    let current = true
    loadPortfolios().catch(() => { if (current) setError('Could not load your portfolios. Please retry.') })
    return () => { current = false }
  }, [loadPortfolios])

  useEffect(() => {
    setHoldings([])
    setTransactions([])
    if (!portfolioId) { setDetailsLoading(false); return }
    let current = true
    loadDetails().catch(() => { if (current) setError('Could not load this portfolio. Please retry.') })
    return () => { current = false; detailsRequest.current += 1 }
  }, [loadDetails, portfolioId])

  useEffect(() => {
    if (!portfolioId) { setAnalytics(null); setAnalyticsLoading(false); return }
    let current = true
    setAnalytics(null)
    setAnalyticsError('')
    setAnalyticsLoading(true)
    const timer = window.setTimeout(() => {
      api.get<Analytics>(`/api/analytics/portfolios/${portfolioId}`)
        .then(({ data }) => { if (current) setAnalytics(data) })
        .catch(() => { if (current) setAnalyticsError('Analytics could not be reached. Your holdings and trades are still available.') })
        .finally(() => { if (current) setAnalyticsLoading(false) })
    }, 700)
    return () => { current = false; window.clearTimeout(timer) }
  }, [portfolioId, transactions.length])

  useEffect(() => {
    let current = true
    setStocksLoading(true)
    setStocksError('')
    api.get<Stock[]>('/api/stocks')
      .then(({ data }) => { if (current) setStocks(data) })
      .catch(() => { if (current) setStocksError('The stock list is unavailable. Try refreshing the page.') })
      .finally(() => { if (current) setStocksLoading(false) })
    return () => { current = false }
  }, [])

  useEffect(() => {
    const selectedStock = stocks.find(stock => stock.id === stockId)
    if (!selectedStock) { latestPriceDate.current = ''; return }
    let current = true
    latestPriceDate.current = ''
    api.get<LatestPrice>(`/api/market/stocks/${encodeURIComponent(selectedStock.symbol)}/latest`)
      .then(({ data }) => {
        if (!current || !data.trading_date) return
        latestPriceDate.current = data.trading_date
        if (!manualDateSelection.current) setTransactionDate(data.trading_date)
      })
      .catch((requestError: unknown) => {
        if (current) setPreviewError(errorMessage(requestError, 'Could not find the latest available trading date. Choose a date manually.'))
      })
    return () => { current = false }
  }, [stockId, stocks])

  useEffect(() => {
    setPreview(null); setPreviewError('')
    if (!portfolioId || !stockId || !transactionDate || !Number.isFinite(quantityNumber) || quantityNumber <= 0) return
    const controller = new AbortController()
    const timer = window.setTimeout(() => {
      setPreviewLoading(true)
      api.get<PricePreview>(`/api/portfolios/${portfolioId}/transactions/preview`, { params: { stockId, transactionType: type, quantity: quantityNumber, date: transactionDate }, signal: controller.signal })
        .then(({ data }) => { if (!controller.signal.aborted) setPreview(data) })
      .catch((requestError: unknown) => {
        if (controller.signal.aborted) return
        const status = (requestError as { response?: { status?: number } })?.response?.status
        const message = status === 503
          ? 'Market data is temporarily unavailable. Retry shortly or choose another available trading date.'
          : errorMessage(requestError, 'No closing price is available for this date. Choose another trading date.')
        setPreviewError(message)
      })
        .finally(() => { if (!controller.signal.aborted) setPreviewLoading(false) })
    }, 250)
    return () => { window.clearTimeout(timer); controller.abort() }
  }, [portfolioId, stockId, transactionDate, type, quantityNumber])

  async function createPortfolio(event: FormEvent) {
    event.preventDefault()
    if (!name.trim()) return
    setBusy(true); setError(''); setNotice('')
    try {
      const { data } = await api.post<Portfolio>('/api/portfolios', { name: name.trim(), description: description.trim() || null })
      setPortfolios(current => [data, ...current])
      setName(''); setDescription('')
      navigate(`/portfolios/${data.id}`)
    } catch (requestError) {
      setError(errorMessage(requestError, 'Could not create the portfolio. Check the name and try again.'))
    } finally { setBusy(false) }
  }

  function startPortfolioEdit() {
    if (!activePortfolio) return
    setEditName(activePortfolio.name)
    setEditDescription(activePortfolio.description || '')
    setEditingPortfolio(true)
    setError('')
  }

  async function updatePortfolio(event: FormEvent) {
    event.preventDefault()
    if (!portfolioId || !editName.trim()) return
    setUpdateBusy(true); setError(''); setNotice('')
    try {
      const { data } = await api.put<Portfolio>(`/api/portfolios/${portfolioId}`, { name: editName.trim(), description: editDescription.trim() || null })
      setPortfolios(current => current.map(portfolio => portfolio.id === data.id ? data : portfolio))
      setEditingPortfolio(false)
      setNotice('Portfolio details updated.')
    } catch (requestError) { setError(errorMessage(requestError, 'Could not update this portfolio. Please try again.')) }
    finally { setUpdateBusy(false) }
  }

  async function record(event: FormEvent) {
    event.preventDefault()
    if (!portfolioId || !stockId) return
    if (!Number.isFinite(quantityNumber) || quantityNumber <= 0 || !preview || previewLoading) {
      setError('Enter a valid quantity and wait for an available historical reference price.')
      return
    }
    setBusy(true); setError(''); setNotice('')
    const body = { stockId, transactionType: type, quantity: quantityNumber, transactionDate: `${transactionDate}T12:00:00Z` }
    const fingerprint = JSON.stringify(body)
    if (!idempotency.current || idempotency.current.fingerprint !== fingerprint) idempotency.current = { fingerprint, key: crypto.randomUUID() }
    try {
      let { data: workflow } = await api.post<Workflow>('/api/v1/sagas/stock-transactions', { portfolioId, ...body }, { headers: { 'Idempotency-Key': idempotency.current.key } })
      for (let attempt = 0; workflow.status === 'RUNNING' && attempt < 12; attempt++) {
        await new Promise(resolve => window.setTimeout(resolve, 1000))
        const { data } = await api.get<Workflow>(`/api/v1/sagas/${workflow.workflowId}`)
        workflow = data
      }
      if (workflow.status !== 'COMPLETED') {
        const stepError = workflow.steps.find(step => step.lastError)?.lastError
        throw new Error(stepError || `Transaction workflow is ${workflow.status.toLowerCase()}. Retry this request to resume safely.`)
      }
      const transactionId = workflow.resultPayload?.transactionId
      await loadDetails()
      const saved = transactions.find(transaction => transaction.id === transactionId) || (await api.get<Transaction[]>(`/api/portfolios/${portfolioId}/transactions`)).data.find(transaction => transaction.id === transactionId)
      if (!saved) throw new Error('The transaction was recorded, but its confirmation is not yet visible. Refresh the transaction history.')
      idempotency.current = null
      setQuantity(''); setPreview(null); manualDateSelection.current = false; setTransactionDate(latestPriceDate.current || todayLocal())
      setNotice(`${type === 'BUY' ? 'Buy' : 'Sell'} recorded for ${saved.symbol}.`)
    } catch (requestError) {
      setError(errorMessage(requestError, 'Could not confirm the transaction. Retry to safely check whether it was recorded.'))
    } finally { setBusy(false) }
  }

  async function removePortfolio() {
    if (!portfolioId || !window.confirm('Delete this portfolio, its holdings, and transaction history?')) return
    setDeleteBusy(true); setError('')
    try {
      await api.delete(`/api/portfolios/${portfolioId}`)
      setPortfolios(current => current.filter(portfolio => portfolio.id !== portfolioId))
      navigate('/portfolios')
    } catch (requestError) { setError(errorMessage(requestError, 'Could not delete this portfolio. Please try again.')) }
    finally { setDeleteBusy(false) }
  }

  return <div className="page-content portfolio-page">
    <div className="page-heading"><div><div className="eyebrow">PORTFOLIO MANAGEMENT <span className="live-dot" /></div><h1>Your <span className="accent">portfolios.</span></h1><p>Organize your BSE holdings and track your transactions.</p></div><div className="date-chip">BSE · INDIA</div></div>
    {error && <div className="form-error portfolio-error" role="alert">{error}</div>}
    {notice && <div className="form-success portfolio-error" role="status">{notice}</div>}
    <div className="portfolio-layout">
      <section className="portfolio-panel" aria-label="Portfolio list and creation">
        <div className="section-title"><div><h2>My portfolios</h2><p>{portfoliosLoading ? 'Loading portfolios…' : `${portfolios.length} portfolio${portfolios.length === 1 ? '' : 's'}`}</p></div></div>
        {!portfoliosLoading && portfolios.length === 0 && <p className="portfolio-empty">Create a portfolio to get started.</p>}
        <div className="portfolio-list">{portfolios.map(portfolio => <button key={portfolio.id} type="button" aria-current={portfolio.id === portfolioId ? 'page' : undefined} className={`portfolio-choice ${portfolio.id === portfolioId ? 'selected' : ''}`} onClick={() => navigate(`/portfolios/${portfolio.id}`)}><strong>{portfolio.name}</strong><span>{portfolio.description || 'No description'}</span></button>)}</div>
        <form className="portfolio-form" onSubmit={createPortfolio}><h3>New portfolio</h3><label>Name<input required maxLength={100} value={name} onChange={event => setName(event.target.value)} placeholder="Long-term investments" /></label><label>Description<input maxLength={1000} value={description} onChange={event => setDescription(event.target.value)} placeholder="Optional note" /></label><button className="primary-button" disabled={busy || !name.trim()}>{busy ? 'Creating…' : <>Create portfolio <span>+</span></>}</button></form>
      </section>
      <section className="portfolio-main">
        {!portfolioId ? <div className="portfolio-empty-card"><div className="stat-icon green">◈</div><h2>{portfolios.length ? 'Select a portfolio' : 'Your portfolio workspace is ready'}</h2><p>{portfolios.length ? 'Choose one from the list or create a new portfolio to view holdings and transactions.' : 'Use the form to create your first portfolio.'}</p></div> : <>
          <div className="portfolio-panel"><div className="portfolio-panel-heading"><div><div className="eyebrow">SELECTED PORTFOLIO</div><h2>{activePortfolio?.name || (portfoliosLoading ? 'Loading portfolio…' : 'Portfolio')}</h2><p>{activePortfolio?.description || 'Your BSE holdings'}</p></div><div className="portfolio-actions"><button className="secondary-button" type="button" onClick={startPortfolioEdit} disabled={!activePortfolio || updateBusy}>Edit</button><button className="danger-button" type="button" onClick={removePortfolio} disabled={deleteBusy}>{deleteBusy ? 'Deleting…' : 'Delete'}</button></div></div>
            {editingPortfolio && <form className="portfolio-edit-form" onSubmit={updatePortfolio}><label>Name<input required maxLength={100} value={editName} onChange={event => setEditName(event.target.value)} autoFocus /></label><label>Description<input maxLength={1000} value={editDescription} onChange={event => setEditDescription(event.target.value)} /></label><div><button className="primary-button" disabled={updateBusy || !editName.trim()}>{updateBusy ? 'Saving…' : 'Save details'}</button><button className="secondary-button" type="button" onClick={() => setEditingPortfolio(false)} disabled={updateBusy}>Cancel</button></div></form>}
            <div className="section-title"><div><h2>Holdings</h2><p>{detailsLoading ? 'Refreshing…' : `${holdings.length} stocks`}</p></div></div>
            {detailsLoading && holdings.length === 0 ? <p className="portfolio-empty">Loading holdings…</p> : holdings.length ? <div className="table-wrap"><table><thead><tr><th>Stock</th><th>Quantity</th><th>Average cost</th><th>Cost basis</th></tr></thead><tbody>{holdings.map(holding => <tr key={holding.id}><td><strong>{holding.symbol}</strong><small>{holding.companyName}</small></td><td>{holding.quantity}</td><td>{money(holding.averageBuyPrice)}</td><td>{money(holding.quantity * holding.averageBuyPrice)}</td></tr>)}</tbody></table></div> : <p className="portfolio-empty">No holdings yet. Record a BUY transaction below.</p>}
          </div>
          <div className="portfolio-panel"><div className="section-title"><div><h2>Record transaction</h2><p>BUY updates weighted average cost. SELL reduces quantity at the existing average cost.</p></div></div>
            <form className="transaction-form" onSubmit={record}>
              <label>Action<select value={type} onChange={event => { setType(event.target.value as 'BUY' | 'SELL'); setError('') }}><option value="BUY">Buy</option><option value="SELL">Sell</option></select></label>
              <label>Stock<select required value={stockId} onChange={event => { setStockId(event.target.value); setPreview(null); setPreviewError('') }} disabled={stocksLoading || stocks.length === 0}><option value="">{stocksLoading ? 'Loading stocks…' : 'Choose a BSE stock'}</option>{stocks.map(stock => <option key={stock.id} value={stock.id}>{stock.symbol} · {stock.companyName}</option>)}</select>{stocksError && <span className="field-hint" role="alert">{stocksError}</span>}</label>
              <label>Quantity<input required min="0.00000001" step="any" type="number" inputMode="decimal" value={quantity} onChange={event => setQuantity(event.target.value)} />{type === 'SELL' && <span className="field-hint">Shares held on the selected date are checked against transaction history.</span>}</label>
              <label>Transaction date<input required type="date" max={todayLocal()} value={transactionDate} onChange={event => { manualDateSelection.current = true; setTransactionDate(event.target.value) }} /><span className="field-hint">Defaults to the latest available price date for the selected stock.</span></label>
              <div className="trade-preview" aria-live="polite"><span>Reference price · {preview?.source || 'historical market close'}</span>{previewLoading ? <strong><span className="spinner small"/> Fetching historical price…</strong> : preview ? <><strong>{money(preview.referencePrice)} per share</strong><small>Requested {preview.requestedDate} · Price date {preview.priceDate}</small><span>Estimated transaction value: <b>{money(preview.estimatedValue)}</b></span></> : previewError ? <span role="alert">{previewError}</span> : <span>Select a stock, quantity and historical trading date.</span>}</div>
              <button className="primary-button" disabled={busy || previewLoading || !stockId || !quantity || !preview}>{busy ? 'Processing journaled transaction…' : `Confirm ${type.toLowerCase()}`}</button>
              {tradeTotal != null && preview && <p className="trade-estimate">{type === 'SELL' ? 'Estimated proceeds' : 'Estimated transaction value'}: <strong>{money(tradeTotal)}</strong></p>}
            </form>
          </div>
          <div className="portfolio-panel"><div className="section-title"><div><h2>Risk &amp; performance</h2><p>BSE Sensex · daily returns · trailing 1 year · updates after trade events are processed</p></div></div>
            {analyticsError ? <p className="portfolio-empty" role="status">{analyticsError}</p> : analyticsLoading ? <p className="portfolio-empty"><span className="spinner small" /> Calculating portfolio analytics…</p> : !analytics ? <p className="portfolio-empty">Analytics are not available yet.</p> : analytics.status !== 'READY' ? <><p className="portfolio-empty">{analytics.message || 'More price history is needed to calculate these metrics.'}</p>{analytics.riskFreeAnnualRate != null && <p className="field-hint">Annual risk-free rate used: {(analytics.riskFreeAnnualRate * 100).toFixed(2)}%</p>}</> : <><div className="analytics-metrics"><div><small>Covariance (annualized)</small><strong>{analytics.annualizedCovariance?.toFixed(6) ?? '—'}</strong></div><div><small>Beta</small><strong>{analytics.beta?.toFixed(3) ?? '—'}</strong></div><div><small>Alpha (annualized)</small><strong>{analytics.annualizedAlpha == null ? '—' : `${(analytics.annualizedAlpha * 100).toFixed(2)}%`}</strong></div><div><small>Sharpe ratio (annualized)</small><strong>{analytics.annualizedSharpe?.toFixed(3) ?? '—'}</strong></div><div><small>Risk-free rate</small><strong>{analytics.riskFreeAnnualRate == null ? '—' : `${(analytics.riskFreeAnnualRate * 100).toFixed(2)}%`}</strong></div></div><p className="portfolio-empty">Based on {analytics.observations} aligned daily observations from {analytics.windowStart} to {analytics.windowEnd}.</p></>}
          </div>
          <div className="portfolio-panel"><div className="section-title"><div><h2>Transaction history</h2><p>Latest transactions first</p></div></div>{detailsLoading && transactions.length === 0 ? <p className="portfolio-empty">Loading transactions…</p> : transactions.length ? <div className="table-wrap"><table><thead><tr><th>Date</th><th>Type</th><th>Stock</th><th>Quantity</th><th>Price</th></tr></thead><tbody>{transactions.map(transaction => <tr key={transaction.id}><td>{new Date(transaction.transactionDate).toLocaleDateString('en-IN')}</td><td><span className={`transaction-pill ${transaction.transactionType.toLowerCase()}`}>{transaction.transactionType}</span></td><td><strong>{transaction.symbol}</strong><small>{transaction.companyName}</small></td><td>{transaction.quantity}</td><td>{money(transaction.price)}</td></tr>)}</tbody></table></div> : <p className="portfolio-empty">No transactions recorded.</p>}</div>
        </>}
      </section>
    </div>
  </div>
}
