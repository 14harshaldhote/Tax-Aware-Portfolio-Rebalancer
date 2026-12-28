import type {
  ApprovalResult, AuditEvent, Attribution, Backtest, BacktestTrigger, CharityPlan, Exclusion, Frontier, HarvestScan,
  Holding, LotView, PortfolioSummary, RebalanceCheck, Restriction, Run, Security, TrackingError, TradeOptions, TradeView,
  TransitionPlan, TaxSummary, WashSale, CorporateAction, Client, HistoryPoint, PriceHistory, AdminUser, RoleInfo, AuditVerification,
  Attention, PreTrade, TaxYtd, AssistantStatus, Flags, Explanation, TaxLetter, AskAnswer,
} from './types'
import { getSession, getToken, setSession } from './auth'
import type { Role, Session } from './auth'

/** Error carrying the API's RFC 9457 problem detail, so screens can show the real reason. */
export class ApiError extends Error {
  constructor(public status: number, message: string) {
    super(message)
  }
}

/** One refresh at a time: if several calls hit 401 together, they all wait for the same refresh. */
let refreshing: Promise<boolean> | null = null

async function refreshSession(): Promise<boolean> {
  const session = getSession()
  if (!session?.refreshToken) return false
  refreshing ??= (async () => {
    try {
      const res = await fetch('/api/v1/auth/refresh', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ refreshToken: session.refreshToken }),
      })
      if (!res.ok) return false
      setSession(toSession(await res.json()))
      return true
    } catch {
      return false
    } finally {
      refreshing = null
    }
  })()
  return refreshing
}

function newIdempotencyKey(): string {
  return typeof crypto !== 'undefined' && 'randomUUID' in crypto
    ? crypto.randomUUID()
    : `${Date.now()}-${Math.random().toString(36).slice(2)}`
}

async function request<T>(path: string, init?: RequestInit, retried = false): Promise<T> {
  const token = getToken()
  const res = await fetch(`/api/v1${path}`, {
    ...init,
    headers: {
      'Content-Type': 'application/json',
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
      ...(init?.headers ?? {}),
    },
  })
  if (res.status === 401 && !path.startsWith('/auth/')) {
    // Access tokens live 15 minutes: try the refresh token once, then repeat the call.
    // A retried POST keeps its Idempotency-Key, so it can't run twice.
    if (!retried && (await refreshSession())) return request<T>(path, init, true)
    setSession(null)
    window.location.assign('/login')
    throw new ApiError(401, 'Signed out')
  }
  if (!res.ok) {
    let detail = res.statusText
    try {
      const body = await res.json()
      detail = body.detail ?? body.title ?? detail
    } catch {
      /* body was not JSON */
    }
    throw new ApiError(res.status, detail)
  }
  if (res.status === 204) return undefined as T
  return res.json() as Promise<T>
}

/** Every POST carries a fresh Idempotency-Key: if the network drops the reply, a retry can't trade twice. */
const post = <T>(path: string, body?: unknown) =>
  request<T>(path, {
    method: 'POST',
    headers: { 'Idempotency-Key': newIdempotencyKey() },
    body: body === undefined ? undefined : JSON.stringify(body),
  })

export function toSession(r: LoginResponse): Session {
  return { token: r.token, refreshToken: r.refreshToken, userId: r.userId, email: r.email, fullName: r.fullName ?? null, roles: r.roles }
}

export interface LoginResponse {
  token: string
  tokenType: string
  expiresAt: string
  refreshToken: string | null
  refreshExpiresAt: string
  userId: number
  email: string
  fullName?: string | null
  roles: Role[]
}

const put = <T>(path: string, body: unknown) =>
  request<T>(path, { method: 'PUT', body: JSON.stringify(body) })

export const api = {
  login: (email: string, password: string) => post<LoginResponse>('/auth/login', { email, password }),
  logout: () => post<void>('/auth/logout', { refreshToken: getSession()?.refreshToken ?? null }),
  audit: (id: number) => request<AuditEvent[]>(`/portfolios/${id}/audit`),
  taxSummary: (id: number) => request<TaxSummary>(`/portfolios/${id}/tax-summary`),
  washSales: (id: number) => request<WashSale[]>(`/portfolios/${id}/wash-sales`),
  corporateActions: () => request<CorporateAction[]>('/corporate-actions'),
  portfolios: () => request<PortfolioSummary[]>('/portfolios'),
  portfolio: (id: number) => request<PortfolioSummary>(`/portfolios/${id}`),
  holdings: (id: number) => request<Holding[]>(`/portfolios/${id}/holdings`),
  lots: (id: number, securityId?: number) =>
    request<LotView[]>(`/portfolios/${id}/lots${securityId ? `?securityId=${securityId}` : ''}`),
  risk: (id: number) => request<TrackingError>(`/portfolios/${id}/risk`),
  harvest: (id: number) => request<HarvestScan>(`/portfolios/${id}/harvest-opportunities`),
  restrictions: (id: number) => request<Restriction[]>(`/portfolios/${id}/restrictions`),
  trades: (id: number) => request<TradeView[]>(`/portfolios/${id}/trades`),
  propose: (id: number, lambdaTax: number, options?: TradeOptions) =>
    post<Run>(`/portfolios/${id}/optimizations`, { lambdaTax, options }),
  securities: () => request<Security[]>('/securities'),
  exclusions: (id: number) => request<Exclusion[]>(`/portfolios/${id}/exclusions`),
  setExclusions: (id: number, securityIds: number[], reason?: string) =>
    put<Exclusion[]>(`/portfolios/${id}/exclusions`, { securityIds, reason }),
  rebalanceCheck: (id: number) => request<RebalanceCheck>(`/portfolios/${id}/rebalance-check`),
  attribution: (id: number, start: string) => request<Attribution>(`/portfolios/${id}/attribution?start=${start}`),
  charity: (id: number, amount: number) => request<CharityPlan>(`/portfolios/${id}/charity?amount=${amount}`),
  runs: (id: number) => request<Run[]>(`/portfolios/${id}/optimizations`),
  run: (runId: number) => request<Run>(`/optimizations/${runId}`),
  approve: (runId: number) => post<ApprovalResult>(`/optimizations/${runId}/approve`),
  reject: (runId: number) => post<Run>(`/optimizations/${runId}/reject`),
  frontier: (id: number) => request<Frontier>(`/portfolios/${id}/frontier`),
  backtest: (id: number, lambda: number, trigger: BacktestTrigger = 'calendar') =>
    request<Backtest>(`/portfolios/${id}/backtest?lambda=${lambda}&trigger=${trigger}`),
  clients: () => request<Client[]>('/clients'),
  client: (householdId: number) => request<Client>(`/clients/${householdId}`),
  attention: () => request<Attention>('/attention'),
  taxYtd: (id: number) => request<TaxYtd>(`/portfolios/${id}/tax-ytd`),
  setGainBudget: (id: number, budget: number | null) => put<TaxYtd>(`/portfolios/${id}/gain-budget`, { budget }),
  preTradeChecks: (runId: number) => request<PreTrade>(`/optimizations/${runId}/checks`),
  history: (id: number, days: number) => request<HistoryPoint[]>(`/portfolios/${id}/history?days=${days}`),
  prices: (id: number, days = 1830) => request<PriceHistory>(`/portfolios/${id}/prices?days=${days}`),
  assistant: () => request<AssistantStatus>('/assistant'),
  flags: (id: number) => request<Flags>(`/portfolios/${id}/flags`),
  explanation: (runId: number) => request<Explanation>(`/optimizations/${runId}/explanation`),
  draftExplanation: (runId: number) => post<Explanation>(`/optimizations/${runId}/explanation`),
  editExplanation: (runId: number, text: string) => put<Explanation>(`/optimizations/${runId}/explanation`, { text }),
  approveExplanation: (runId: number) => post<Explanation>(`/optimizations/${runId}/explanation/approve`),
  taxLetter: (id: number, year?: number) => post<TaxLetter>(`/portfolios/${id}/tax-letter`, { year: year ?? null }),
  ask: (id: number, question: string) => post<AskAnswer>(`/portfolios/${id}/ask`, { question }),
  adminUsers: () => request<AdminUser[]>('/admin/users'),
  adminRoles: () => request<RoleInfo[]>('/admin/roles'),
  setUserRoles: (userId: number, roles: Role[]) => put<AdminUser>(`/admin/users/${userId}/roles`, { roles }),
  setUserActive: (userId: number, active: boolean) => put<AdminUser>(`/admin/users/${userId}/active`, { active }),
  verifyAudit: () => request<AuditVerification>('/admin/audit/verify'),
  transition: (id: number, annualGainBudget: number, years: number) =>
    post<TransitionPlan>(`/portfolios/${id}/transition-plan`, { annualGainBudget, years }),
}
