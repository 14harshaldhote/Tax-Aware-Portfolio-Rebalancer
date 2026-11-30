import type {
  ApprovalResult, Backtest, Frontier, HarvestScan, Holding, LotView, PortfolioSummary, Restriction, Run,
  TrackingError, TradeView, TransitionPlan,
} from './types'
import { getToken, setToken } from './auth'

/** Error carrying the API's RFC 9457 problem detail, so screens can show the real reason. */
export class ApiError extends Error {
  constructor(public status: number, message: string) {
    super(message)
  }
}

async function request<T>(path: string, init?: RequestInit): Promise<T> {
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
    // Expired or missing token: drop it and go to the sign-in page.
    setToken(null)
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
  return res.json() as Promise<T>
}

const post = <T>(path: string, body?: unknown) =>
  request<T>(path, { method: 'POST', body: body === undefined ? undefined : JSON.stringify(body) })

export interface LoginResponse {
  token: string
  tokenType: string
  expiresAt: string
  email: string
  role: string
}

export const api = {
  login: (email: string, password: string) => post<LoginResponse>('/auth/login', { email, password }),
  portfolios: () => request<PortfolioSummary[]>('/portfolios'),
  portfolio: (id: number) => request<PortfolioSummary>(`/portfolios/${id}`),
  holdings: (id: number) => request<Holding[]>(`/portfolios/${id}/holdings`),
  lots: (id: number, securityId?: number) =>
    request<LotView[]>(`/portfolios/${id}/lots${securityId ? `?securityId=${securityId}` : ''}`),
  risk: (id: number) => request<TrackingError>(`/portfolios/${id}/risk`),
  harvest: (id: number) => request<HarvestScan>(`/portfolios/${id}/harvest-opportunities`),
  restrictions: (id: number) => request<Restriction[]>(`/portfolios/${id}/restrictions`),
  trades: (id: number) => request<TradeView[]>(`/portfolios/${id}/trades`),
  propose: (id: number, lambdaTax: number) => post<Run>(`/portfolios/${id}/optimizations`, { lambdaTax }),
  runs: (id: number) => request<Run[]>(`/portfolios/${id}/optimizations`),
  run: (runId: number) => request<Run>(`/optimizations/${runId}`),
  approve: (runId: number) => post<ApprovalResult>(`/optimizations/${runId}/approve`),
  reject: (runId: number) => post<Run>(`/optimizations/${runId}/reject`),
  frontier: (id: number) => request<Frontier>(`/portfolios/${id}/frontier`),
  backtest: (id: number, lambda: number) => request<Backtest>(`/portfolios/${id}/backtest?lambda=${lambda}`),
  transition: (id: number, annualGainBudget: number, years: number) =>
    post<TransitionPlan>(`/portfolios/${id}/transition-plan`, { annualGainBudget, years }),
}
