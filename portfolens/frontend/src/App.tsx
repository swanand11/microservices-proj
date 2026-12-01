import { Navigate, Route, Routes } from 'react-router-dom'
import { AuthProvider } from './auth/AuthContext'
import { AppLayout } from './components/AppLayout'
import { ProtectedRoute } from './components/ProtectedRoute'
import { DashboardPage } from './pages/DashboardPage'
import { PortfolioPage } from './pages/PortfolioPage'
import { LoginPage } from './pages/LoginPage'
import { ProfilePage } from './pages/ProfilePage'
import { RegisterPage } from './pages/RegisterPage'
import { MarketExplorerPage } from './pages/MarketExplorerPage'
import { RiskAnalysisPage } from './pages/RiskAnalysisPage'
import { OptimizationPage } from './pages/OptimizationPage'
import { StockAnalysisPage } from './pages/StockAnalysisPage'
import { InsightsPage } from './pages/InsightsPage'

export default function App() {
  return <AuthProvider><Routes>
    <Route path="/" element={<Navigate to="/dashboard" replace />} />
    <Route path="/login" element={<LoginPage />} />
    <Route path="/register" element={<RegisterPage />} />
    <Route element={<ProtectedRoute />}><Route element={<AppLayout />}>
      <Route path="/dashboard" element={<DashboardPage />} />
      <Route path="/portfolios" element={<PortfolioPage />} />
      <Route path="/portfolios/:portfolioId" element={<PortfolioPage />} />
      <Route path="/market" element={<MarketExplorerPage />} />
      <Route path="/stock-analysis" element={<StockAnalysisPage />} />
      <Route path="/risk" element={<RiskAnalysisPage />} />
      <Route path="/optimization" element={<OptimizationPage />} />
      <Route path="/insights" element={<InsightsPage />} />
      <Route path="/profile" element={<ProfilePage />} />
    </Route></Route>
    <Route path="*" element={<Navigate to="/" replace />} />
  </Routes></AuthProvider>
}
