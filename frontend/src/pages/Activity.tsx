// nexxo-fp: 379cfe53
import { useTransactionsPaged } from '../api/queries'
import { TransactionRow } from '../components/TransactionRow'
import { Button, ButtonLink, Card, EmptyState, ErrorState, Loading, PageHeader } from '../components/ui'
import { errorMessage } from '../lib/errors'
import { useTitle } from '../lib/useTitle'

export function Activity() {
  useTitle('Activity')
  const q = useTransactionsPaged(20)
  const items = q.data?.pages.flatMap((p) => p.items) ?? []

  return (
    <div>
      <PageHeader title="Activity" subtitle="Every movement in your wallet, newest first." actions={<ButtonLink to="/send">Send money</ButtonLink>} />
      <Card>
        {q.isPending ? (
          <Loading />
        ) : q.isError && items.length === 0 ? (
          <ErrorState error={q.error} onRetry={() => q.refetch()} />
        ) : items.length === 0 ? (
          <EmptyState title="No transactions yet">Top-ups, transfers and payments will show up here.</EmptyState>
        ) : (
          <>
            <ul className="-mx-2 divide-y divide-slate-100 sm:-mx-3">
              {items.map((t) => (
                <TransactionRow key={t.id} t={t} />
              ))}
            </ul>
            {q.isFetchNextPageError && (
              <p role="alert" className="mt-3 text-sm text-rose-600">
                {errorMessage(q.error)}
              </p>
            )}
            <div className="mt-4 flex justify-center">
              {q.hasNextPage ? (
                <Button variant="secondary" onClick={() => q.fetchNextPage()} loading={q.isFetchingNextPage}>
                  Load more
                </Button>
              ) : (
                <p className="text-xs text-slate-400">That's everything.</p>
              )}
            </div>
          </>
        )}
      </Card>
    </div>
  )
}
