import { Navigate, Route, Routes } from 'react-router-dom'
import { api } from './api/client'
import { useAsync } from './api/useAsync'
import Layout from './components/Layout'
import { ErrorBox, Loading } from './components/ui'
import ActivityPage from './pages/ActivityPage'
import BacktestPage from './pages/BacktestPage'
import HarvestPage from './pages/HarvestPage'
import OptimizePage from './pages/OptimizePage'
import OverviewPage from './pages/OverviewPage'
import ProposalPage from './pages/ProposalPage'
import TransitionPage from './pages/TransitionPage'

function Home() {
  const { data, error, reload } = useAsync(() => api.portfolios(), [])
  if (error) return <div className="p-8"><ErrorBox message={`Cannot reach the API: ${error}`} onRetry={reload} /></div>
  if (!data) return <Loading />
  if (data.length === 0) return <div className="p-8">No portfolios yet. Run the seed job.</div>
  return <Navigate to={`/p/${data[0].id}/overview`} replace />
}

export default function App() {
  return (
    <Routes>
      <Route path="/" element={<Home />} />
      <Route path="/p/:pid" element={<Layout />}>
        <Route index element={<Navigate to="overview" replace />} />
        <Route path="overview" element={<OverviewPage />} />
        <Route path="harvest" element={<HarvestPage />} />
        <Route path="optimize" element={<OptimizePage />} />
        <Route path="transition" element={<TransitionPage />} />
        <Route path="backtest" element={<BacktestPage />} />
        <Route path="activity" element={<ActivityPage />} />
        <Route path="runs/:runId" element={<ProposalPage />} />
      </Route>
      <Route path="*" element={<Navigate to="/" replace />} />
    </Routes>
  )
}
