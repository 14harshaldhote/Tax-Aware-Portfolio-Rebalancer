import { render, screen, waitFor } from '@testing-library/react'
import { fetchTlsInfo } from '../api/tlsInfo'
import TlsNotice from '../components/TlsNotice'

describe('TlsNotice', () => {
  afterEach(() => vi.restoreAllMocks())

  it('warns when the browser fell back to a classical key exchange', async () => {
    render(<TlsNotice load={async () => ({ group: 'X25519', quantumSafe: false })} />)
    expect(await screen.findByRole('alert')).toHaveTextContent('not quantum-safe')
    expect(screen.getByRole('alert')).toHaveTextContent('X25519')
  })

  it('stays quiet on a post-quantum connection or when the check is not there', async () => {
    const safe = vi.fn(async () => ({ group: 'X25519MLKEM768', quantumSafe: true }))
    const { rerender } = render(<TlsNotice load={safe} />)
    await waitFor(() => expect(safe).toHaveBeenCalled())
    expect(screen.queryByRole('alert')).toBeNull()
    const missing = vi.fn(async () => null)
    rerender(<TlsNotice load={missing} />)
    await waitFor(() => expect(missing).toHaveBeenCalled())
    expect(screen.queryByRole('alert')).toBeNull()
  })

  it('reads nginx\'s answer and ignores anything else', async () => {
    const json = (body: unknown, ok = true, type = 'application/json') =>
      ({ ok, headers: new Headers({ 'content-type': type }), json: async () => body }) as Response
    const f = vi.spyOn(globalThis, 'fetch')
    f.mockResolvedValueOnce(json({ group: '0x11ec', quantumSafe: true }))
    expect(await fetchTlsInfo()).toEqual({ group: '0x11ec', quantumSafe: true })
    f.mockResolvedValueOnce(json({}, false))
    expect(await fetchTlsInfo()).toBeNull()
    f.mockResolvedValueOnce(json('<html>', true, 'text/html'))
    expect(await fetchTlsInfo()).toBeNull()
  })
})
