import { useEffect, useRef, useState } from 'react'
import { useNavigate } from 'react-router-dom'
import { api } from '../api/client'
import { getSession, setSession } from '../api/auth'
import Icon from './Icon'
import { Avatar } from './ui'

const ROLE_LABEL: Record<string, string> = {
  CLIENT: 'Client', ADVISOR: 'Advisor', APPROVER: 'Approver', VIEWER: 'Viewer', ADMIN: 'Administrator',
}

/** Signed-in user at the top right: name and role, with sign-out in its menu. */
export default function UserMenu() {
  const [open, setOpen] = useState(false)
  const box = useRef<HTMLDivElement>(null)
  const navigate = useNavigate()
  const session = getSession()
  const name = session?.fullName ?? session?.email ?? ''
  const roles = session?.roles.map((r) => ROLE_LABEL[r] ?? r).join(', ') ?? ''

  useEffect(() => {
    if (!open) return
    const close = (e: MouseEvent | KeyboardEvent) => {
      if (e instanceof KeyboardEvent ? e.key === 'Escape' : !box.current?.contains(e.target as Node)) setOpen(false)
    }
    document.addEventListener('mousedown', close)
    document.addEventListener('keydown', close)
    return () => { document.removeEventListener('mousedown', close); document.removeEventListener('keydown', close) }
  }, [open])

  async function signOut() {
    // Revoke on the server (refresh family and this access token), then forget locally.
    try { await api.logout() } catch { /* already signed out */ }
    setSession(null)
    navigate('/login')
  }

  return (
    <div className="relative" ref={box}>
      <button
        type="button"
        aria-haspopup="menu"
        aria-expanded={open}
        onClick={() => setOpen(!open)}
        className="flex items-center gap-2.5 rounded-xl border border-transparent py-1 pl-1 pr-2.5 text-left transition hover:border-white/10 hover:bg-white/[0.04]"
      >
        <span aria-hidden="true"><Avatar name={name || '?'} size="sm" /></span>
        <span className="leading-tight">
          <span className="block text-[13px] font-medium text-white">{name}</span>
          <span className="block text-[11px] text-slate-500">{roles}</span>
        </span>
        <Icon name="chevron" className="h-4 w-4 text-slate-400" />
      </button>

      {open && (
        <div role="menu" className="absolute right-0 z-30 mt-2 w-64 overflow-hidden rounded-2xl border border-white/10 bg-raised/95 shadow-2xl shadow-black/60 backdrop-blur-xl">
          <div className="border-b border-white/[0.06] px-4 py-3">
            <div className="truncate text-sm font-medium text-white">{name}</div>
            <div className="truncate text-xs text-slate-500">{session?.email}</div>
          </div>
          <button
            role="menuitem"
            onClick={signOut}
            className="flex w-full items-center gap-2.5 px-4 py-2.5 text-sm text-slate-600 transition hover:bg-white/[0.05] hover:text-white"
          >
            <Icon name="logout" className="h-4 w-4" /> Sign out
          </button>
        </div>
      )}
    </div>
  )
}
