// nexxo-fp: 81334624
import { Link } from 'react-router-dom'
import { useBankTopUpUrl, useRecentTransactions, useWallet } from '../api/queries'
import { useAuth } from '../auth/AuthContext'
import { TransactionRow } from '../components/TransactionRow'
import { ButtonAnchor, ButtonLink, Card, EmptyState, ErrorState, Loading } from '../components/ui'
import { formatUsd } from '../lib/money'
import { useTitle } from '../lib/useTitle'

/** Groups the VA number in blocks of 4 for readability: 9704 0000 0000 0001. */
const groupVa = (va: string) => va.replace(/(.{4})(?=.)/g, '$1 ')

export function Dashboard() {
  useTitle('Home')
  const { me } = useAuth()
  const wallet = useWallet()
  const topUpUrl = useBankTopUpUrl(wallet.data?.vaNumber)
  const recent = useRecentTransactions(5)

  return (
    <div className="space-y-6">
      <h1 className="text-2xl font-semibold tracking-tight">Hi, {me?.displayName}</h1>

      <section
        aria-labelledby="balance-label"
        className="rounded-2xl bg-linear-to-br from-indigo-600 to-indigo-800 p-6 text-white shadow-md sm:p-8"
      >
        {wallet.isPending ? (
          <div className="animate-pulse space-y-3" role="status" aria-label="Loading balance">
            <div className="h-4 w-24 rounded bg-white/30" />
            <div className="h-10 w-48 rounded bg-white/30" />
          </div>
        ) : wallet.isError ? (
          <div role="alert">
            <p className="font-semibold">Could not load your balance.</p>
            <button type="button" className="mt-2 text-sm underline" onClick={() => wallet.refetch()}>
              Try again
            </button>
          </div>
        ) : (
          <>
            <p id="balance-label" className="text-sm text-indigo-100">
              Available balance
            </p>
            <p className="mt-1 text-4xl font-bold tracking-tight tabular-nums sm:text-5xl">{formatUsd(wallet.data.balanceMinor)}</p>
            <p className="mt-3 text-sm text-indigo-100">
              Virtual account (for bank top-ups): <span className="font-mono text-white">{groupVa(wallet.data.vaNumber)}</span>
            </p>
          </>
        )}
        <div className="mt-6 flex flex-wrap gap-3">
          <ButtonLink to="/send" variant="secondary" className="ring-0!">
            Send
          </ButtonLink>
          <ButtonAnchor
            href={topUpUrl}
            variant="ghost"
            className="text-white! ring-1 ring-white/50 hover:bg-white/10!"
          >
            Top up at bank
          </ButtonAnchor>
        </div>
      </section>

      <Card
        title="Recent activity"
        actions={
          <Link to="/activity" className="text-sm font-semibold text-indigo-600 hover:underline">
            See all activity
          </Link>
        }
      >
        {recent.isPending ? (
          <Loading />
        ) : recent.isError ? (
          <ErrorState error={recent.error} onRetry={() => recent.refetch()} />
        ) : recent.data.items.length === 0 ? (
          <EmptyState title="No activity yet">
            Top up at the bank or ask a friend to send you money. Your transactions will show up here.
          </EmptyState>
        ) : (
          <ul className="-mx-2 divide-y divide-slate-100 sm:-mx-3">
            {recent.data.items.slice(0, 5).map((t) => (
              <TransactionRow key={t.id} t={t} />
            ))}
          </ul>
        )}
      </Card>
    </div>
  )
}
