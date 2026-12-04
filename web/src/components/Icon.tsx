/** A small set of outline icons (24px grid, 1.6 stroke), drawn inline so there is no icon dependency. */
const PATHS: Record<string, string> = {
  clients: 'M15 19.1a9.4 9.4 0 0 0 5.6-.9 4 4 0 0 0-7.6-2M15 19.1v-.1c0-1.1-.3-2.2-.8-3.1M15 19.1A11.9 11.9 0 0 1 9 20.5a12 12 0 0 1-6.6-1.4v-.1a6.6 6.6 0 0 1 12.2-3.1M12 6.4a3.4 3.4 0 1 1-6.8 0 3.4 3.4 0 0 1 6.8 0Zm8.3 2.2a2.6 2.6 0 1 1-5.3 0 2.6 2.6 0 0 1 5.3 0Z',
  overview: 'M3.8 13.1h4.5v7H3.8zM9.8 8.6h4.5v11.5H9.8zM15.8 4h4.5v16.1h-4.5z',
  harvest: 'M2.3 6 9 12.8l4.3-4.3 8.4 8.3m0 0V10m0 6.8h-6.8',
  optimize: 'M10.5 6h9.8M10.5 6a1.5 1.5 0 1 1-3 0m3 0a1.5 1.5 0 1 0-3 0M3.8 6h3.7m3 12h9.8m-9.8 0a1.5 1.5 0 0 1-3 0m3 0a1.5 1.5 0 0 0-3 0m-3.7 0h3.7m9-6h3.8m-3.8 0a1.5 1.5 0 0 1-3 0m3 0a1.5 1.5 0 0 0-3 0m0 0H3.8',
  transition: 'M7.5 21 3 16.5m0 0L7.5 12M3 16.5h13.5m0-13.5L21 7.5m0 0L16.5 12M21 7.5H7.5',
  backtest: 'M12 6v6h4.5m4.5 0a9 9 0 1 1-18 0 9 9 0 0 1 18 0Z',
  taxes: 'M9 14.3 15 8.3m-5.6.4h.01m4.6 5.6h.01M19.5 4.8v16.5l-3.8-1.5-3.7 1.5-3.8-1.5-3.7 1.5V4.8c0-1.1.8-2.1 1.9-2.2a48.5 48.5 0 0 1 11.2 0c1.1.1 1.9 1.1 1.9 2.2ZM9.8 8.6a.4.4 0 1 1-.8 0 .4.4 0 0 1 .8 0Zm4.5 5.6a.4.4 0 1 1-.8 0 .4.4 0 0 1 .8 0Z',
  activity: 'M8.3 6.8h12m-12 5.2h12m-12 5.3h12M3.8 6.8h.01v.01H3.8V6.8Zm.4 0a.4.4 0 1 1-.8 0 .4.4 0 0 1 .8 0ZM3.8 12h.01v.01H3.8V12Zm.4 0a.4.4 0 1 1-.8 0 .4.4 0 0 1 .8 0Zm-.4 5.3h.01v.01H3.8v-.01Zm.4 0a.4.4 0 1 1-.8 0 .4.4 0 0 1 .8 0Z',
  shield: 'M9 12.8 11.3 15 15 9.8m-3-7.1A12 12 0 0 1 3.6 6 12 12 0 0 0 3 9.8c0 5.6 3.8 10.3 9 11.6 5.2-1.3 9-6 9-11.6 0-1.3-.2-2.6-.6-3.8h-.2c-3.2 0-6.1-1.2-8.2-3.3Z',
  logout: 'M15.8 9V5.3c0-1.3-1-2.3-2.3-2.3h-6c-1.2 0-2.2 1-2.2 2.3v13.4c0 1.3 1 2.3 2.2 2.3h6c1.3 0 2.3-1 2.3-2.3V15m3 0 3-3m0 0-3-3m3 3H9',
  chevron: 'm8.3 15 3.7 3.8 3.8-3.8m-7.5-6L12 5.3 15.8 9',
  search: 'm21 21-5.2-5.2m0 0A7.5 7.5 0 1 0 5.2 5.2a7.5 7.5 0 0 0 10.6 10.6Z',
  check: 'm4.5 12.8 6 6 9-13.5',
  wallet: 'M21 12a2.3 2.3 0 0 0-2.3-2.3H15a3 3 0 1 1-6 0H5.3A2.3 2.3 0 0 0 3 12m18 0v6a2.3 2.3 0 0 1-2.3 2.3H5.3A2.3 2.3 0 0 1 3 18v-6m18 0V9M3 12V9m18 0a2.3 2.3 0 0 0-2.3-2.3H5.3A2.3 2.3 0 0 0 3 9m18 0V6a2.3 2.3 0 0 0-2.3-2.3H5.3A2.3 2.3 0 0 0 3 6v3',
  trend: 'M2.3 18 9 11.3l4.3 4.3a20.9 20.9 0 0 1 5.8-10l2.6-1m0 0-5.9-2.3m5.9 2.3-2.2 5.9',
  layers: 'M6.4 7.4 12 4.3l5.6 3.1L12 10.5 6.4 7.4Zm0 4.6L12 15.1l5.6-3.1M6.4 16.6 12 19.7l5.6-3.1',
}

export type IconName = keyof typeof PATHS

export default function Icon({ name, className = 'h-[18px] w-[18px]' }: { name: IconName; className?: string }) {
  return (
    <svg aria-hidden viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth={1.6} strokeLinecap="round"
      strokeLinejoin="round" className={className}>
      <path d={PATHS[name]} />
    </svg>
  )
}

/** The product mark: a balance beam over rising bars, in the cyan-to-violet brand gradient. */
export function Logo({ className = 'h-9 w-9' }: { className?: string }) {
  return (
    <svg aria-hidden viewBox="0 0 40 40" className={className}>
      <defs>
        <linearGradient id="logo-g" x1="0" y1="0" x2="40" y2="40" gradientUnits="userSpaceOnUse">
          <stop offset="0" stopColor="#22d8f5" />
          <stop offset="1" stopColor="#7a63ff" />
        </linearGradient>
        <filter id="logo-glow" x="-50%" y="-50%" width="200%" height="200%">
          <feGaussianBlur stdDeviation="2.2" result="b" />
          <feMerge><feMergeNode in="b" /><feMergeNode in="SourceGraphic" /></feMerge>
        </filter>
      </defs>
      <rect x="1" y="1" width="38" height="38" rx="11" fill="#0b111a" stroke="url(#logo-g)" strokeWidth="1.5" />
      <g filter="url(#logo-glow)">
        <rect x="10" y="21" width="4.5" height="9" rx="2" fill="url(#logo-g)" opacity=".55" />
        <rect x="17.75" y="17" width="4.5" height="13" rx="2" fill="url(#logo-g)" opacity=".8" />
        <rect x="25.5" y="13" width="4.5" height="17" rx="2" fill="url(#logo-g)" />
        <path d="M8.5 14.5 L31.5 9" stroke="#2cf0a8" strokeWidth="1.8" strokeLinecap="round" />
        <circle cx="20" cy="11.8" r="1.9" fill="#2cf0a8" />
      </g>
    </svg>
  )
}
