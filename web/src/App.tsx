import type { ReactElement } from 'react'
import { Navigate, Route, Routes } from 'react-router-dom'
import { getToken } from './api/auth'
import { api } from './api/client'
import { useAsync } from './api/useAsync'
import Layout from './components/Layout'
import TlsNotice from './components/TlsNotice'
import { ErrorBox, Loading } from './components/ui'
import ActivityPage from './pages/ActivityPage'
import AdminPage from './pages/AdminPage'
import ChartsPage from './pages/ChartsPage'
import ClientsPage from './pages/ClientsPage'
import BacktestPage from './pages/BacktestPage'
import HarvestPage from './pages/HarvestPage'
import HouseholdPage from './pages/HouseholdPage'
import LoginPage from './pages/LoginPage'
import OptimizePage from './pages/OptimizePage'
import OverviewPage from './pages/OverviewPage'
import ProposalPage from './pages/ProposalPage'
import TaxPage from './pages/TaxPage'
import TransitionPage from './pages/TransitionPage'

function Home() {
  const { data, error, reload } = useAsync(() => api.portfolios(), [])
  if (error) return <div className="p-8"><ErrorBox message={`Cannot reach the API: ${error}`} onRetry={reload} /></div>
  if (!data) return <Loading />
  if (data.length === 0) return <div className="p-8">No portfolios yet. Run the seed job.</div>
  return <Navigate to={`/p/${data[0].id}/overview`} replace />
}

/** Pages behind sign-in. The API is the real gate; this just avoids a flash of 401s. */
function RequireAuth({ children }: { children: ReactElement }) {
  return getToken() ? children : <Navigate to="/login" replace />
}

export default function App() {
  return (
    <>
    <TlsNotice />
    <Routes>
      <Route path="/login" element={<LoginPage />} />
      <Route path="/" element={<RequireAuth><Home /></RequireAuth>} />
      <Route element={<RequireAuth><Layout /></RequireAuth>}>
        <Route path="/clients" element={<ClientsPage />} />
        <Route path="/clients/:householdId" element={<HouseholdPage />} />
        <Route path="/admin" element={<AdminPage />} />
      </Route>
      <Route path="/p/:pid" element={<RequireAuth><Layout /></RequireAuth>}>
        <Route index element={<Navigate to="overview" replace />} />
        <Route path="overview" element={<OverviewPage />} />
        <Route path="harvest" element={<HarvestPage />} />
        <Route path="optimize" element={<OptimizePage />} />
        <Route path="transition" element={<TransitionPage />} />
        <Route path="charts" element={<ChartsPage />} />
        <Route path="backtest" element={<BacktestPage />} />
        <Route path="taxes" element={<TaxPage />} />
        <Route path="activity" element={<ActivityPage />} />
        <Route path="runs/:runId" element={<ProposalPage />} />
      </Route>
      <Route path="*" element={<Navigate to="/" replace />} />
    </Routes>
    </>
  )
}
