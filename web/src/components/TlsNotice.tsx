import { useEffect, useState } from 'react'
import { fetchTlsInfo, type TlsInfo } from '../api/tlsInfo'

/**
 * A warning across the top of every page, sign-in included, when this browser's connection did not
 * use the post-quantum key exchange (an older browser fell back to X25519 or P-256). Such a session
 * could be recorded now and decrypted later by a quantum computer. Shows nothing when the check
 * can't be made (the Vite dev server has no /tls-info).
 */
export default function TlsNotice({ load = fetchTlsInfo }: { load?: () => Promise<TlsInfo | null> }) {
  const [info, setInfo] = useState<TlsInfo | null>(null)
  useEffect(() => {
    let live = true
    load().then((i) => { if (live) setInfo(i) }).catch(() => {})
    return () => { live = false }
  }, [load])
  if (!info || info.quantumSafe) return null
  return (
    <div role="alert" className="border-b border-amber-400/30 bg-amber-500/10 px-6 py-2 text-center text-[13px] text-amber-300">
      This connection is not quantum-safe: your browser used {info.group ? <code>{info.group}</code> : 'an older key exchange'} instead
      of X25519MLKEM768. Traffic from this session could be decrypted later. Update your browser (recent Chrome, Edge,
      Firefox and Safari support it).
    </div>
  )
}
