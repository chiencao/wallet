// nexxo-fp: 51339128
import { useQuery } from '@tanstack/react-query'
import { Link, useParams } from 'react-router-dom'
import { api } from '../api/client'
import { keys } from '../api/queries'
import type { TransactionDetail as Detail } from '../api/types'
import { Money, PostingAmount, SignedAmount } from '../components/Amount'
import { Badge, Card, DL, ErrorState, Loading, Mono, PageHeader } from '../components/ui'
import { statusOf } from '../lib/errors'
import { formatDateTime } from '../lib/format'
import { formatUsd } from '../lib/money'
import { describe, postingAccount, sumPostings, typeLabel } from '../lib/transactions'
import { useTitle } from '../lib/useTitle'

export function TransactionDetail() {
  useTitle('Transaction')
  const { id = '' } = useParams()
  const q = useQuery({ queryKey: keys.transaction(id), queryFn: () => api<Detail>(`/api/transactions/${encodeURIComponent(id)}`) })

  const back = (
    <Link to="/activity" className="text-sm font-semibold text-indigo-600 hover:underline">
      ← Back to activity
    </Link>
  )

  if (q.isPending) return <Loading />
  if (q.isError)
    return (
      <div className="space-y-4">
        {back}
        <ErrorState
          error={q.error}
          title={statusOf(q.error) === 404 ? 'Transaction not found' : 'Could not load the transaction'}
          onRetry={statusOf(q.error) === 404 ? undefined : () => q.refetch()}
        />
      </div>
    )

  const t = q.data
  const postings = t.postings ?? []
  const sum = sumPostings(postings)

  return (
    <div className="space-y-6">
      {back}
      <PageHeader title={describe(t)} subtitle={formatDateTime(t.createdAt)} />

      <Card>
        <p className="text-sm text-slate-500">Amount</p>
        <SignedAmount minor={t.amountMinor} direction={t.direction} className="text-3xl" />
        <div className="mt-4">
          <DL
            rows={[
              ['Direction', <Badge tone={t.direction === 'IN' ? 'green' : 'red'}>{t.direction === 'IN' ? 'Money in' : 'Money out'}</Badge>],
              ['Type', typeLabel(t.type)],
              ['Counterparty', t.counterparty ?? '—'],
              ['Memo', t.memo || '—'],
              ['Time', formatDateTime(t.createdAt)],
              ['Balance after', <Money minor={t.balanceAfterMinor} />],
              ['Transaction ID', <Mono>{t.id}</Mono>],
            ]}
          />
        </div>
      </Card>

      <Card title="Ledger entries">
        <p className="mb-3 text-sm text-slate-500">
          Double-entry postings of this journal entry. Negative = money leaves the account, positive = money enters. Balance after is shown for your own wallet only.
        </p>
        {postings.length === 0 ? (
          <p className="text-sm text-slate-500">No ledger lines were returned for this transaction.</p>
        ) : (
          <div className="overflow-x-auto">
            <table className="min-w-full text-sm">
              <thead>
                <tr className="border-b border-slate-200 text-left text-xs uppercase tracking-wide text-slate-500">
                  <th scope="col" className="py-2 pr-4 font-medium">Account</th>
                  <th scope="col" className="py-2 pr-4 text-right font-medium">Amount</th>
                  <th scope="col" className="py-2 text-right font-medium">Balance after</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-100">
                {postings.map((p, i) => (
                  <tr key={p.id ?? i}>
                    <td className="py-2 pr-4">{postingAccount(p)}</td>
                    <td className="py-2 pr-4 text-right">
                      <PostingAmount minor={p.amountMinor} />
                    </td>
                    <td className="py-2 text-right">
                      <Money minor={p.balanceAfterMinor} />
                    </td>
                  </tr>
                ))}
              </tbody>
              <tfoot>
                <tr className="border-t border-slate-200 font-semibold">
                  <td className="py-2 pr-4">Sum</td>
                  <td className="py-2 pr-4 text-right tabular-nums">{Number.isNaN(sum) ? '—' : formatUsd(sum)}</td>
                  <td />
                </tr>
              </tfoot>
            </table>
            <p className={`mt-3 text-sm ${sum === 0 ? 'text-emerald-700' : 'text-rose-700'}`} role="status">
              {sum === 0 ? '✓ Entries sum to $0.00 (balanced).' : `✗ Entries do not sum to $0.00 (${Number.isNaN(sum) ? 'invalid amount' : formatUsd(sum)}).`}
            </p>
          </div>
        )}
      </Card>
    </div>
  )
}
