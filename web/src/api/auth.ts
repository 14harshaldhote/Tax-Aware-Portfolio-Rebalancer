/**
 * Holds the JWT for this browser tab.
 *
 * sessionStorage (not localStorage) so the token dies with the tab. Any script on the page can read
 * it either way; an httpOnly cookie would hide it from scripts but bring back CSRF handling. For a
 * single-page app talking to its own API, a short-lived bearer token is the usual trade-off.
 */
const KEY = 'rebalancer.token'

let memory: string | null = null

export function getToken(): string | null {
  try {
    return sessionStorage.getItem(KEY) ?? memory
  } catch {
    return memory
  }
}

export function setToken(token: string | null) {
  memory = token
  try {
    if (token) sessionStorage.setItem(KEY, token)
    else sessionStorage.removeItem(KEY)
  } catch {
    /* storage blocked: the in-memory copy still works until reload */
  }
}
