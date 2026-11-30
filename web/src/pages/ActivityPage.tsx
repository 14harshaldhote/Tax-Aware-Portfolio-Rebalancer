import { useParams } from 'react-router-dom'
import { api } from '../api/client'
import { useAsync } from '../api/useAsync'
import { Badge, ErrorBox, Loading, PageHeader } from '../components/ui'
import { money2, shares } from '../format'

const reasonTone = { HARVEST: 'green', REBALANCE: 'indigo', TRANSITION: 'amber' } as const

export default function ActivityPage() {
  const pid = Number(useParams().pid)
  const trades = useAsync(() => api.trades(pid), [pid])
  if (trades.error) return <ErrorBox message={trades.error} onRetry={trades.reload} />
  if (!trades.data) return <Loading />
  return (
    <>
      <PageHeader title="Trade history" subtitle="Every trade with the reason it happened, newest first." />
      <div className="card overflow-x-auto p-0">
        <table className="min-w-full divide-y divide-slate-100">
          <thead className="bg-slate-50">
            <tr>
              <th className="th">Date</th><th className="th">Side</th><th className="th">Ticker</th>
              <th className="th text-right">Shares</th><th className="th text-right">Price</th><th className="th">Reason</th>
            </tr>
          </thead>
          <tbody className="divide-y divide-slate-100">
            {trades.data.slice(0, 300).map((t) => (
              <tr key={t.id}>
                <td className="td">{t.tradeDate}</td>
                <td className="td"><Badge tone={t.side === 'BUY' ? 'indigo' : 'slate'}>{t.side}</Badge></td>
                <td className="td font-medium">{t.ticker}</td>
                <td className="td text-right">{shares(t.quantity)}</td>
                <td className="td text-right">{money2(t.price)}</td>
                <td className="td"><Badge tone={reasonTone[t.reason as keyof typeof reasonTone] ?? 'slate'}>{t.reason}</Badge></td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </>
  )
}
