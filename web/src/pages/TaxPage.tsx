import { useParams } from 'react-router-dom'
import { api } from '../api/client'
import { useAsync } from '../api/useAsync'
import type { CorporateAction, TaxYear } from '../api/types'
import { Badge, ErrorBox, Loading, PageHeader, StatCard } from '../components/ui'
import { CharityCard } from '../components/Analytics'
import { money, pct, shares, signedMoney, tone } from '../format'

const kindLabel: Record<CorporateAction['kind'], string> = {
  SPLIT: 'Split', CASH_DIVIDEND: 'Dividend', STOCK_MERGER: 'Merger', SPINOFF: 'Spin-off',
}

function describe(a: CorporateAction): string {
  switch (a.kind) {
    case 'SPLIT': return `${a.ratio}-for-1`
    case 'CASH_DIVIDEND': return `$${a.cashPerShare} per share`
    case 'STOCK_MERGER': return `${a.ratio} ${a.newTicker} per share`
    case 'SPINOFF': return `${a.ratio} ${a.newTicker} per share, ${pct(a.basisAllocation ?? 0, 0)} of basis`
  }
}

export default function TaxPage() {
  const pid = Number(useParams().pid)
  const summary = useAsync(() => api.taxSummary(pid), [pid])
  const washes = useAsync(() => api.washSales(pid), [pid])
  const actions = useAsync(() => api.corporateActions(), [])

  if (summary.error) return <ErrorBox message={summary.error} onRetry={summary.reload} />
  if (!summary.data) return <Loading />
  const s = summary.data
  const current: TaxYear | undefined = s.years[s.years.length - 1]
  const names = new Map(s.accounts.map((a) => [a.id, a.name]))

  return (
    <>
      <PageHeader
        title="Taxes"
        subtitle={<>Household {s.household ?? ''}: {s.accounts.map((a) => (
          <span key={a.id} className="mr-2">{a.name} <Badge tone={a.accountType === 'IRA' ? 'amber' : 'slate'}>{a.accountType}</Badge></span>
        ))}</>}
      />
      {current && (
        <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
          <StatCard label={`${current.year} estimated tax`} value={signedMoney(current.estimatedTax)}
            valueClass={tone(current.estimatedTax, true)} hint={`ST ${pct(s.rateShortTerm, 0)} · LT ${pct(s.rateLongTerm, 0)}`} />
          <StatCard label="Offset against income" value={money(current.ordinaryIncomeOffset)} hint="net capital loss, up to $3,000 a year" />
          <StatCard label="Loss carried forward" value={money(-(current.carryForwardShortTerm + current.carryForwardLongTerm))}
            hint={`ST ${money(-current.carryForwardShortTerm)} · LT ${money(-current.carryForwardLongTerm)}`} />
          <StatCard label="Deferred by wash sales" value={money(current.washSaleDeferred)}
            hint={current.washSaleLostInIra > 0 ? `${money(current.washSaleLostInIra)} lost to IRA purchases` : 'added to the replacement lots’ basis'} />
        </div>
      )}

      <div className="card mt-6 overflow-x-auto p-0">
        <h2 className="px-5 pt-4 font-semibold">Netting by year</h2>
        <p className="px-5 text-sm text-slate-500">
          Gains after wash-sale deferrals, taxable accounts only. A loss on one side offsets a gain on the other; a net loss
          offsets up to $3,000 of income and the rest carries forward, keeping its short- or long-term character.
        </p>
        <table className="mt-2 min-w-full divide-y divide-slate-100">
          <thead className="bg-slate-50">
            <tr>
              <th className="th">Year</th><th className="th text-right">Short-term</th><th className="th text-right">Long-term</th>
              <th className="th text-right">Carried in</th><th className="th text-right">Net ST</th><th className="th text-right">Net LT</th>
              <th className="th text-right">Income offset</th><th className="th text-right">Carry forward</th>
              <th className="th text-right">Dividends</th><th className="th text-right">Est. tax</th>
            </tr>
          </thead>
          <tbody className="divide-y divide-slate-100">
            {s.years.length === 0 && <tr><td className="td text-slate-500" colSpan={10}>No realised gains or income yet.</td></tr>}
            {s.years.map((y) => (
              <tr key={y.year}>
                <td className="td font-medium">{y.year}</td>
                <td className={`td text-right ${tone(y.shortTerm)}`}>{signedMoney(y.shortTerm)}</td>
                <td className={`td text-right ${tone(y.longTerm)}`}>{signedMoney(y.longTerm)}</td>
                <td className="td text-right">{signedMoney(y.carryInShortTerm + y.carryInLongTerm)}</td>
                <td className="td text-right">{signedMoney(y.netShortTerm)}</td>
                <td className="td text-right">{signedMoney(y.netLongTerm)}</td>
                <td className="td text-right">{money(y.ordinaryIncomeOffset)}</td>
                <td className="td text-right">{signedMoney(y.carryForwardShortTerm + y.carryForwardLongTerm)}</td>
                <td className="td text-right">{money(y.dividends)}</td>
                <td className={`td text-right font-medium ${tone(y.estimatedTax, true)}`}>{signedMoney(y.estimatedTax)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>

      <div className="mt-6 grid gap-6 lg:grid-cols-2">
        <div className="card overflow-x-auto p-0">
          <h2 className="px-5 pt-4 font-semibold">Wash sales</h2>
          <p className="px-5 text-sm text-slate-500">A loss matched to a purchase within 30 days in any household account.</p>
          {washes.error && <ErrorBox message={washes.error} />}
          <table className="mt-2 min-w-full divide-y divide-slate-100">
            <thead className="bg-slate-50">
              <tr><th className="th">Sold</th><th className="th">Replaced in</th><th className="th text-right">Shares</th><th className="th text-right">Deferred</th></tr>
            </thead>
            <tbody className="divide-y divide-slate-100">
              {washes.data?.length === 0 && <tr><td className="td text-slate-500" colSpan={4}>None.</td></tr>}
              {washes.data?.map((w) => (
                <tr key={w.id}>
                  <td className="td"><span className="font-medium">{w.ticker}</span> {w.saleDate}</td>
                  <td className="td">
                    {names.get(w.replacementPortfolioId) ?? `#${w.replacementPortfolioId}`}, {w.replacementBought}{' '}
                    {w.permanent && <Badge tone="red">lost (IRA)</Badge>}
                  </td>
                  <td className="td text-right">{shares(w.shares)}</td>
                  <td className="td text-right">{money(w.disallowedLoss)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
        <div className="card overflow-x-auto p-0">
          <h2 className="px-5 pt-4 font-semibold">Corporate actions</h2>
          <p className="px-5 text-sm text-slate-500">Applied to every holder’s lots on the ex-date.</p>
          {actions.error && <ErrorBox message={actions.error} />}
          <table className="mt-2 min-w-full divide-y divide-slate-100">
            <thead className="bg-slate-50">
              <tr><th className="th">Ex-date</th><th className="th">Security</th><th className="th">Action</th><th className="th text-right">Portfolios</th></tr>
            </thead>
            <tbody className="divide-y divide-slate-100">
              {actions.data?.length === 0 && <tr><td className="td text-slate-500" colSpan={4}>None.</td></tr>}
              {actions.data?.map((a) => (
                <tr key={a.id}>
                  <td className="td">{a.exDate}</td>
                  <td className="td font-medium">{a.ticker}</td>
                  <td className="td"><Badge tone="indigo">{kindLabel[a.kind]}</Badge> {describe(a)}</td>
                  <td className="td text-right">{a.portfolios}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </div>
      <div className="mt-6"><CharityCard pid={pid} /></div>
    </>
  )
}
