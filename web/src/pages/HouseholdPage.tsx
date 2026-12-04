import { Link, useParams } from 'react-router-dom'
import { api } from '../api/client'
import { useAsync } from '../api/useAsync'
import type { RebalanceCheck, TaxYtd } from '../api/types'
import { AttentionPanel } from '../components/Attention'
import { budgetTone } from '../components/budget'
import Icon from '../components/Icon'
import { Avatar, Badge, Chip, Delta, ErrorBox, Loading, PageHeader, Panel, StatCard } from '../components/ui'
import { chart } from '../chartTheme'
import { money, moneyCompact, pct, rowTone, signedMoney, signedPct, tone } from '../format'

const SERIES = [chart.series1, chart.series2, chart.series3, chart.benchmark]

interface AccountExtras { check?: RebalanceCheck; ytd?: TaxYtd }

/** One household across all its accounts: combined value, the split by account, and one tax year for all of them. */
export default function HouseholdPage() {
  const hid = Number(useParams().householdId)
  const client = useAsync(() => api.client(hid), [hid])
  const ids = client.data?.accounts.map((a) => a.id) ?? []
  const key = ids.join(',')
  const extras = useAsync(async () => {
    const rows = await Promise.all(ids.map(async (id) => {
      const [check, ytd] = await Promise.allSettled([api.rebalanceCheck(id), api.taxYtd(id)])
      return [id, {
        check: check.status === 'fulfilled' ? check.value : undefined,
        ytd: ytd.status === 'fulfilled' ? ytd.value : undefined,
      }] as const
    }))
    return new Map<number, AccountExtras>(rows)
  }, [key])
  const first = ids[0]
  const tax = useAsync(() => (first ? api.taxSummary(first) : Promise.resolve(null)), [first])
  const washes = useAsync(() => (first ? api.washSales(first) : Promise.resolve([])), [first])

  if (client.error) return <ErrorBox message={client.error} onRetry={client.reload} />
  if (!client.data) return <Loading />
  const c = client.data
  const ret = c.costBasis > 0 ? c.unrealizedGain / c.costBasis : 0
  const ytds = [...(extras.data?.values() ?? [])].map((e) => e.ytd).filter((y): y is TaxYtd => !!y)
  const saved = ytds.reduce((a, y) => a + y.estimatedTaxSaved, 0)
  const harvested = ytds.reduce((a, y) => a + y.lossesHarvested, 0)
  const year = tax.data?.years[tax.data.years.length - 1]
  const names = new Map(c.accounts.map((a) => [a.id, a.name]))

  return (
    <>
      <PageHeader
        eyebrow={<Link to="/clients" className="hover:text-slate-700">Clients</Link>}
        title={<span className="flex items-center gap-3"><Avatar name={c.name} size="lg" />{c.name}</span>}
        subtitle={<>
          {c.segment && <Chip>{c.segment}</Chip>}
          {c.contactName && <Chip>{c.contactName}</Chip>}
          <Chip>{c.accounts.length} accounts</Chip>
        </>}
      />

      <div className="grid grid-cols-2 gap-4 xl:grid-cols-4">
        <StatCard label="Combined value" value={money(c.totalValue)} valueClass="glow-cyan" icon={<Icon name="wallet" />}
          hint={`${moneyCompact(c.costBasis)} cost basis`} />
        <StatCard label="Unrealised gain" value={signedMoney(c.unrealizedGain)} icon={<Icon name="trend" />}
          valueClass={`${tone(c.unrealizedGain)} ${c.unrealizedGain >= 0 ? 'glow-green' : 'glow-red'}`}
          hint={<span className="flex items-center gap-2"><Delta value={ret}>{signedPct(ret, 1)}</Delta> on cost</span>} />
        <StatCard label={`Tax saved, ${new Date().getFullYear()}`} value={extras.data ? money(saved) : '…'} icon={<Icon name="harvest" />}
          valueClass={saved > 0 ? 'text-emerald-600 glow-green' : ''} hint={`${money(harvested)} of losses harvested`} />
        <StatCard label="Household tax estimate" value={year ? signedMoney(year.estimatedTax) : '–'} icon={<Icon name="taxes" />}
          valueClass={year ? tone(year.estimatedTax, true) : ''}
          hint={year ? `${year.year} · all taxable accounts netted together` : 'no realised gains yet'} />
      </div>

      <Panel title="Accounts" flush className="mt-5 overflow-hidden">
        <div className="px-5 pb-4">
          <div className="flex h-3 gap-0.5 overflow-hidden rounded-full" role="img"
            aria-label={c.accounts.map((a) => `${a.name} ${pct(a.totalValue / c.totalValue, 0)}`).join(', ')}>
            {c.accounts.map((a, i) => (
              <div key={a.id} style={{ width: `${(a.totalValue / c.totalValue) * 100}%`, background: SERIES[i % SERIES.length] }} />
            ))}
          </div>
          <div className="mt-2 flex flex-wrap gap-x-5 gap-y-1 text-xs text-slate-600">
            {c.accounts.map((a, i) => (
              <span key={a.id} className="flex items-center gap-1.5">
                <span className="h-2 w-2 rounded-sm" style={{ background: SERIES[i % SERIES.length] }} />
                {a.name} <span className="tabular-nums text-slate-500">{pct(a.totalValue / c.totalValue, 1)}</span>
              </span>
            ))}
          </div>
        </div>
        <div className="overflow-x-auto">
          <table className="min-w-full">
            <thead className="table-head">
              <tr>
                <th className="th pl-5">Account</th>
                <th className="th">Type</th>
                <th className="th text-right">Value</th>
                <th className="th text-right">Unrealised</th>
                <th className="th text-right">Return</th>
                <th className="th text-right">Tracking error</th>
                <th className="th text-right">Tax saved YTD</th>
                <th className="th pr-5">Gains budget</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-white/[0.04]">
              {c.accounts.map((a) => {
                const r = a.costBasis > 0 ? a.unrealizedGain / a.costBasis : 0
                const e = extras.data?.get(a.id)
                const te = e?.check?.trackingError
                const y = e?.ytd
                return (
                  <tr key={a.id} className={rowTone(a.unrealizedGain)}>
                    <td className="td pl-5">
                      <Link to={`/p/${a.id}/overview`} className="font-semibold text-slate-900 hover:text-sky-700 hover:underline">{a.name}</Link>
                      <div className="text-xs text-slate-500">{a.openLots} lots</div>
                    </td>
                    <td className="td">{a.accountType === 'IRA' ? <Badge tone="sky">IRA</Badge> : <Badge>Taxable</Badge>}</td>
                    <td className="td text-right font-medium">{money(a.totalValue)}</td>
                    <td className={`td text-right font-semibold ${tone(a.unrealizedGain)}`}>{signedMoney(a.unrealizedGain)}</td>
                    <td className="td text-right"><Delta value={r}>{signedPct(r, 1)}</Delta></td>
                    <td className={`td text-right tabular-nums ${te != null && te > 0.015 ? 'text-amber-600' : ''}`}>
                      {te == null ? (extras.data ? '–' : '…') : pct(te)}
                    </td>
                    <td className="td text-right tabular-nums">{y ? money(y.estimatedTaxSaved) : '…'}</td>
                    <td className="td pr-5">
                      {a.accountType === 'IRA' ? <span className="text-xs text-slate-500">not taxed</span>
                        : y?.gainBudget == null ? <span className="text-xs text-slate-500">{y ? 'no limit' : '…'}</span>
                          : <MiniMeter used={y.budgetUsed ?? 0} label={`${moneyCompact(Math.max(0, y.netGains))} / ${moneyCompact(y.gainBudget)}`} />}
                    </td>
                  </tr>
                )
              })}
            </tbody>
          </table>
        </div>
      </Panel>

      <div className="mt-5 grid gap-5 xl:grid-cols-3">
        <AttentionPanel householdId={hid} limit={6} compact />
        <Panel title={year ? `Tax year ${year.year}, household` : 'Tax year, household'}>
          {tax.error && <ErrorBox message={tax.error} />}
          {!tax.data && !tax.error && <Loading />}
          {tax.data && !year && <p className="text-sm text-slate-500">No realised gains or income yet.</p>}
          {year && (
            <dl className="divide-y divide-white/[0.04] text-sm">
              <Row label="Short-term realised" value={signedMoney(year.shortTerm)} cls={tone(year.shortTerm)} />
              <Row label="Long-term realised" value={signedMoney(year.longTerm)} cls={tone(year.longTerm)} />
              <Row label="Losses carried in" value={signedMoney(year.carryInShortTerm + year.carryInLongTerm)} />
              <Row label="Offset against income" value={money(year.ordinaryIncomeOffset)} />
              <Row label="Carried forward" value={signedMoney(year.carryForwardShortTerm + year.carryForwardLongTerm)} />
              <Row label="Deferred by wash sales" value={money(year.washSaleDeferred)} cls={year.washSaleDeferred > 0 ? 'text-amber-600' : ''} />
              <Row label="Estimated tax" value={signedMoney(year.estimatedTax)} cls={`font-semibold ${tone(year.estimatedTax, true)}`} />
            </dl>
          )}
        </Panel>
        <Panel title="Wash sales across accounts" flush className="overflow-hidden">
          {washes.error && <div className="px-5"><ErrorBox message={washes.error} /></div>}
          {washes.data?.length === 0 && <p className="px-5 pb-5 text-sm text-slate-500">None.</p>}
          {!!washes.data?.length && (
            <ul className="divide-y divide-white/[0.04] text-sm">
              {washes.data.slice(0, 8).map((w) => (
                <li key={w.id} className="flex items-center justify-between gap-3 px-5 py-2.5">
                  <div className="min-w-0">
                    <div className="font-medium text-slate-900">{w.ticker} <span className="text-xs font-normal text-slate-500">sold {w.saleDate}</span></div>
                    <div className="truncate text-xs text-slate-500">
                      {names.get(w.lossPortfolioId) ?? `#${w.lossPortfolioId}`} → {names.get(w.replacementPortfolioId) ?? `#${w.replacementPortfolioId}`}
                    </div>
                  </div>
                  <div className="text-right">
                    <div className="tabular-nums text-amber-600">{money(w.disallowedLoss)}</div>
                    {w.permanent && <Badge tone="red">lost (IRA)</Badge>}
                  </div>
                </li>
              ))}
            </ul>
          )}
        </Panel>
      </div>
    </>
  )
}

function Row({ label, value, cls = '' }: { label: string; value: string; cls?: string }) {
  return (
    <div className="flex items-center justify-between py-2">
      <dt className="text-slate-500">{label}</dt>
      <dd className={`tabular-nums ${cls}`}>{value}</dd>
    </div>
  )
}

function MiniMeter({ used, label }: { used: number; label: string }) {
  const t = budgetTone(used)
  return (
    <div className="flex items-center gap-2">
      <div className="relative h-1.5 w-20 rounded-full bg-white/[0.08]" role="meter" aria-label="Gains budget used"
        aria-valuemin={0} aria-valuemax={100} aria-valuenow={Math.round(used * 100)}>
        <div className={`absolute inset-y-0 left-0 rounded-full ${t.bar}`} style={{ width: `${Math.min(100, used * 100)}%` }} />
      </div>
      <span className="text-xs tabular-nums text-slate-500">{label}</span>
    </div>
  )
}
