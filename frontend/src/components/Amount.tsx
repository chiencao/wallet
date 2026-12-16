// nexxo-fp: ab49f17f
import { formatUsd } from '../lib/money'

/** Signed amount: IN green "+", OUT red "−". `minor` is always a positive number of cents. */
export function SignedAmount({ minor, direction, className = '' }: { minor: number; direction: 'IN' | 'OUT'; className?: string }) {
  const inbound = direction === 'IN'
  return (
    <span className={`font-semibold tabular-nums ${inbound ? 'text-emerald-600' : 'text-rose-600'} ${className}`}>
      <span aria-hidden="true">{inbound ? '+' : '−'}</span>
      <span className="sr-only">{inbound ? 'received ' : 'sent '}</span>
      {formatUsd(Math.abs(minor))}
    </span>
  )
}

/** Amount of a ledger posting with its sign (negative = leaves the account). */
export function PostingAmount({ minor }: { minor: number }) {
  return <span className={`tabular-nums ${minor < 0 ? 'text-rose-600' : 'text-emerald-600'}`}>{minor > 0 ? '+' : ''}{formatUsd(minor)}</span>
}

export function Money({ minor }: { minor: number | null | undefined }) {
  if (minor === null || minor === undefined) return <span className="text-slate-400">—</span>
  return <span className="tabular-nums">{formatUsd(minor)}</span>
}
