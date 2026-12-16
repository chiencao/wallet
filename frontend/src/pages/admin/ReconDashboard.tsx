// nexxo-fp: d1ae1779
import { useState, type FormEvent, type ReactNode } from 'react'
import { useInfiniteQuery, useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Link, useNavigate } from 'react-router-dom'
import { normalizeRuns, normalizeSummary, pick, reconKeys } from '../../api/admin'
import { api } from '../../api/client'
import { Money } from '../../components/Amount'
import { Alert, Badge, Button, Card, EmptyState, ErrorState, Loading, PageHeader } from '../../components/ui'
import { errorMessage, slugOf, statusOf } from '../../lib/errors'
import { formatDateTime, formatDuration, yesterdayUtc } from '../../lib/format'
import { useTitle } from '../../lib/useTitle'
import { OkBadge, RunStatusBadge, Th } from './common'

function Tile({ label, children, sub }: { label: string; children: ReactNode; sub?: ReactNode }) {
  return (
    <div className="rounded-2xl bg-white p-4 shadow-sm ring-1 ring-slate-200">
      <p className="text-xs font-medium uppercase tracking-wide text-slate-500">{label}</p>
      <div className="mt-2 text-lg font-semibold text-slate-900">{children}</div>
      {sub && <div className="mt-1 text-xs text-slate-500">{sub}</div>}
    </div>
  )
}

export function ReconDashboard() {
  useTitle('Reconciliation')
  const navigate = useNavigate()
  const queryClient = useQueryClient()
  const [businessDate, setBusinessDate] = useState(yesterdayUtc())
  const [todayUtc] = useState(() => new Date().toISOString().slice(0, 10))

  const summary = useQuery({
    queryKey: reconKeys.summary,
    queryFn: async () => normalizeSummary(await api<unknown>('/api/admin/reconciliation/summary')),
  })

  const runs = useInfiniteQuery({
    queryKey: reconKeys.runs,
    initialPageParam: '' as string,
    queryFn: async ({ pageParam }) =>
      normalizeRuns(await api<unknown>(`/api/admin/reconciliation/runs${pageParam ? `?cursor=${encodeURIComponent(pageParam)}` : ''}`)),
    getNextPageParam: (last) => last.nextCursor || undefined,
    // Poll while a run is in progress.
    refetchInterval: (q) => (q.state.data?.pages.some((p) => p.items.some((r) => r.status === 'RUNNING')) ? 2000 : false),
  })
  const runItems = runs.data?.pages.flatMap((p) => p.items) ?? []
  const anyRunning = runItems.some((r) => r.status === 'RUNNING') || summary.data?.lastRun?.status === 'RUNNING'

  const runNow = useMutation({
    mutationFn: (date: string) => api<unknown>('/api/admin/reconciliation/runs', { method: 'POST', body: { businessDate: date } }),
    onSettled: () => {
      queryClient.invalidateQueries({ queryKey: reconKeys.summary })
      queryClient.invalidateQueries({ queryKey: reconKeys.runs })
    },
  })

  const submit = (e: FormEvent) => {
    e.preventDefault()
    if (!/^\d{4}-\d{2}-\d{2}$/.test(businessDate)) return
    runNow.mutate(businessDate)
  }

  const s = summary.data
  const startedRunId = pick<string>(runNow.data, 'id', 'runId')
  const running409 = runNow.isError && (slugOf(runNow.error) === 'reconciliation-running' || statusOf(runNow.error) === 409)

  return (
    <div className="space-y-6">
      <PageHeader title="Reconciliation" subtitle="Daily check of the ledger and the bank statement (UTC business days)." />

      {summary.isPending ? (
        <Loading />
      ) : summary.isError ? (
        <ErrorState error={summary.error} onRetry={() => summary.refetch()} />
      ) : (
        <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
          <Tile
            label="Last run"
            sub={s?.lastRun ? `${s.lastRun.businessDate} · finished ${formatDateTime(s.lastRun.finishedAt)}` : 'No run yet'}
          >
            {s?.lastRun ? (
              <Link to={`/admin/reconciliation/runs/${s.lastRun.id}`} className="hover:underline">
                <RunStatusBadge status={s.lastRun.status} />
              </Link>
            ) : (
              '—'
            )}
          </Tile>
          <Tile label="Open issues" sub="Across all runs">
            <span className={(s?.openIssues ?? 0) > 0 ? 'text-amber-600' : 'text-emerald-600'}>{s?.openIssues ?? '—'}</span>
          </Tile>
          <Tile label="Ledger integrity" sub="Entries sum to 0, balances = postings">
            <OkBadge ok={s?.ledgerOk} okText="Balanced" badText="Imbalance" />
          </Tile>
          <Tile
            label="Wallet vs bank"
            sub={
              <>
                <span className="block">
                  Wallet ledger <Money minor={s?.walletBalanceMinor} /> · Bank <Money minor={s?.bankBalanceMinor} />
                </span>
                {s?.bankClosingDate && <span className="block">Bank closing of {s.bankClosingDate}</span>}
                {typeof s?.liveSettlementMinor === 'number' && (
                  <span className="block">
                    Live: users hold <Money minor={s.liveSettlementMinor} />
                  </span>
                )}
              </>
            }
          >
            <OkBadge ok={s?.balanceOk} okText="Match" badText="Mismatch" />
          </Tile>
        </div>
      )}

      <Card title="Run now">
        <form onSubmit={submit} className="flex flex-wrap items-end gap-3">
          <div>
            <label htmlFor="business-date" className="block text-sm font-medium text-slate-700">
              Business date (UTC)
            </label>
            <input
              id="business-date"
              type="date"
              required
              value={businessDate}
              max={todayUtc}
              onChange={(e) => setBusinessDate(e.target.value)}
              className="mt-1 rounded-lg border-0 px-3 py-2 text-sm shadow-sm ring-1 ring-inset ring-slate-300 focus:ring-2 focus:ring-indigo-600"
            />
          </div>
          <Button type="submit" loading={runNow.isPending} disabled={anyRunning}>
            {anyRunning ? 'A run is in progress…' : 'Run now'}
          </Button>
        </form>
        <div className="mt-3" aria-live="polite">
          {runNow.isSuccess && (
            <Alert tone="success">
              Reconciliation started for {businessDate}.{' '}
              {startedRunId && (
                <Link className="font-semibold underline" to={`/admin/reconciliation/runs/${startedRunId}`}>
                  Open the run
                </Link>
              )}
            </Alert>
          )}
          {running409 && <Alert tone="warning" title="A reconciliation is already running">{errorMessage(runNow.error)}</Alert>}
          {runNow.isError && !running409 && <Alert title="Could not start the run">{errorMessage(runNow.error)}</Alert>}
        </div>
        <p className="mt-2 text-xs text-slate-500">A manual re-run for a date keeps the old run and marks it superseded.</p>
      </Card>

      <Card title="Runs">
        {runs.isPending ? (
          <Loading />
        ) : runs.isError && runItems.length === 0 ? (
          <ErrorState error={runs.error} onRetry={() => runs.refetch()} />
        ) : runItems.length === 0 ? (
          <EmptyState title="No reconciliation runs yet">Use “Run now” above or wait for the daily job (01:00 UTC).</EmptyState>
        ) : (
          <>
            <div className="-mx-5 overflow-x-auto sm:-mx-6">
              <table className="min-w-full text-sm">
                <thead className="border-b border-slate-200">
                  <tr>
                    <Th>Date</Th>
                    <Th>Trigger</Th>
                    <Th>Status</Th>
                    <Th right>Matched</Th>
                    <Th right>Issues</Th>
                    <Th right>Duration</Th>
                    <Th>Started</Th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-slate-100">
                  {runItems.map((r) => (
                    <tr
                      key={r.id}
                      className={`cursor-pointer hover:bg-slate-50 ${r.superseded ? 'text-slate-400' : ''}`}
                      onClick={() => navigate(`/admin/reconciliation/runs/${r.id}`)}
                    >
                      <td className="px-3 py-2 font-medium">
                        <Link to={`/admin/reconciliation/runs/${r.id}`} className="hover:underline" onClick={(e) => e.stopPropagation()}>
                          {r.businessDate || '—'}
                        </Link>
                        {r.superseded && (
                          <span className="ml-2">
                            <Badge>Superseded</Badge>
                          </span>
                        )}
                      </td>
                      <td className="px-3 py-2">{r.trigger || '—'}</td>
                      <td className="px-3 py-2">
                        <RunStatusBadge status={r.status} />
                      </td>
                      <td className="px-3 py-2 text-right tabular-nums">{r.matchedCount ?? '—'}</td>
                      <td className="px-3 py-2 text-right tabular-nums">{r.issueCount ?? '—'}</td>
                      <td className="px-3 py-2 text-right tabular-nums">{formatDuration(r.startedAt, r.finishedAt)}</td>
                      <td className="px-3 py-2 whitespace-nowrap">{formatDateTime(r.startedAt)}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
            {runs.hasNextPage && (
              <div className="mt-4 flex justify-center">
                <Button variant="secondary" onClick={() => runs.fetchNextPage()} loading={runs.isFetchingNextPage}>
                  Load more
                </Button>
              </div>
            )}
          </>
        )}
      </Card>
    </div>
  )
}
