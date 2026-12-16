// nexxo-fp: 4342d88d
import { Link } from 'react-router-dom'
import type { TransactionItem } from '../api/types'
import { describe, typeLabel } from '../lib/transactions'
import { formatUsd } from '../lib/money'
import { formatDateTime } from '../lib/format'
import { SignedAmount } from './Amount'

/** One line of the activity list; the whole row links to the detail page. */
export function TransactionRow({ t }: { t: TransactionItem }) {
  const inbound = t.direction === 'IN'
  return (
    <li>
      <Link
        to={`/activity/${t.id}`}
        className="flex items-center gap-3 px-2 py-3 transition hover:bg-slate-50 focus-visible:bg-slate-50 sm:px-3"
      >
        <span
          aria-hidden="true"
          className={`grid h-9 w-9 shrink-0 place-items-center rounded-full text-sm font-bold ${
            inbound ? 'bg-emerald-50 text-emerald-600' : 'bg-rose-50 text-rose-600'
          }`}
        >
          {inbound ? '↓' : '↑'}
        </span>
        <span className="min-w-0 flex-1">
          <span className="block truncate font-medium text-slate-900">{describe(t)}</span>
          <span className="block truncate text-xs text-slate-500">
            {typeLabel(t.type)} · {formatDateTime(t.createdAt)}
            {t.memo ? ` · “${t.memo}”` : ''}
          </span>
        </span>
        <span className="text-right">
          <SignedAmount minor={t.amountMinor} direction={t.direction} className="block" />
          {typeof t.balanceAfterMinor === 'number' && (
            <span className="block text-xs text-slate-500 tabular-nums">Balance {formatUsd(t.balanceAfterMinor)}</span>
          )}
        </span>
      </Link>
    </li>
  )
}
