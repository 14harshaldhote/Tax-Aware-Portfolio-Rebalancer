/**
 * Holds this tab's session: a short-lived access token (JWT), the refresh token that renews it,
 * and who is signed in (id, email, roles) so screens can hide buttons a role can't use.
 *
 * sessionStorage (not localStorage) so the session dies with the tab. Any script on the page can
 * read it either way; an httpOnly cookie would hide it from scripts but bring back CSRF handling.
 * The API is the real gate: hiding a button is only a convenience.
 */
export type Role = 'CLIENT' | 'ADVISOR' | 'APPROVER' | 'VIEWER' | 'ADMIN'

export interface Session {
  token: string
  refreshToken: string | null
  userId: number
  email: string
  fullName?: string | null
  roles: Role[]
}

const KEY = 'rebalancer.session'

let memory: Session | null = null

export function getSession(): Session | null {
  try {
    const raw = sessionStorage.getItem(KEY)
    return raw ? (JSON.parse(raw) as Session) : memory
  } catch {
    return memory
  }
}

export function setSession(session: Session | null) {
  memory = session
  try {
    if (session) sessionStorage.setItem(KEY, JSON.stringify(session))
    else sessionStorage.removeItem(KEY)
  } catch {
    /* storage blocked: the in-memory copy still works until reload */
  }
}

export function getToken(): string | null {
  return getSession()?.token ?? null
}

/** Kept for callers that only have a token (tests); clears the session when given null. */
export function setToken(token: string | null) {
  if (!token) setSession(null)
  else setSession({ ...(getSession() ?? { refreshToken: null, userId: 0, email: '', roles: [] }), token })
}

export function hasRole(...roles: Role[]): boolean {
  const mine = getSession()?.roles ?? []
  return roles.some((r) => mine.includes(r))
}

/** May this user trade or ask for proposals? (CLIENT, ADVISOR, ADMIN) */
export const canTrade = () => hasRole('CLIENT', 'ADVISOR', 'ADMIN')
/** May this user approve or reject someone else's proposal? (APPROVER, ADMIN) */
export const canApprove = () => hasRole('APPROVER', 'ADMIN')

const LAST_PID = 'rebalancer.lastPortfolio'

/** The portfolio last opened in this tab, so the sidebar can go back to it from the client book. */
export function lastPortfolio(): number | null {
  try {
    const v = sessionStorage.getItem(LAST_PID)
    return v ? Number(v) : null
  } catch {
    return null
  }
}

export function rememberPortfolio(pid: number) {
  try {
    sessionStorage.setItem(LAST_PID, String(pid))
  } catch {
    /* storage blocked */
  }
}

export const isStaff = () => hasRole('ADVISOR', 'APPROVER', 'VIEWER', 'ADMIN')
