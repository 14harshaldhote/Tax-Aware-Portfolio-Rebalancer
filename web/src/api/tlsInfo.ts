/** What nginx reports at /tls-info about this browser's connection. */
export type TlsInfo = { group: string; quantumSafe: boolean }

/** null when the check isn't there (the Vite dev server) or the answer isn't nginx's. */
export async function fetchTlsInfo(): Promise<TlsInfo | null> {
  const r = await fetch('/tls-info', { cache: 'no-store' })
  if (!r.ok || !(r.headers.get('content-type') ?? '').includes('json')) return null
  const body = (await r.json()) as Partial<TlsInfo>
  return typeof body.quantumSafe === 'boolean' ? { group: String(body.group ?? ''), quantumSafe: body.quantumSafe } : null
}
