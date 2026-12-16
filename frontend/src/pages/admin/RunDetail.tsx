// nexxo-fp: 307345a3
import { useState, type FormEvent } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Link, useParams } from 'react-router-dom'
import { detailsEntries, normalizeRunDetail, reconKeys } from '../../api/admin'
import { api } from '../../api/client'
import type { ReconciliationItem, ResolveAction } from '../../api/types'
import { Money } from '../../components/Amount'
import { Alert, Badge, Button, Card, DL, EmptyState, ErrorState, Loading, Modal, Mono, PageHeader } from '../../components/ui'
import { errorMessage, fieldErrors, slugOf, statusOf } from '../../lib/errors'
import { formatDateTime, formatDuration } from '../../lib/format'
import { useTitle } from '../../lib/useTitle'
import { ItemStatusBadge, OkBadge, RunStatusBadge, Th } from './common'

const KIND_LABEL: Record<string, string> = {
  MISSING_IN_WALLET: 'Missing in wallet',
  MISSING_IN_BANK: 'Missing in bank',
  AMOUNT_MISMATCH: 'Amount mismatch',
  LEDGER_IMBALANCE: 'Ledger imbalance',
  BALANCE_MISMATCH: 'Balance mismatch',
}

const ACTION_LABEL: Record<ResolveAction, string> = {
  POST_MISSING_DEPOSIT: 'Post missing deposit',
  MARK_RESOLVED: 'Mark resolved',
}

/** Item details object → compact "key: value" lines (…Minor as money). */
function Details({ details }: { details: unknown }) {
  const entries = detailsEntries(details)
  if (entries.length === 0) return null
  return (
    <ul className="space-y-0.5 text-xs">
      {entries.map(([k, v]) => (
        <li key={k || 'text'}>
          {k && <span className="text-slate-400">{k}: </span>}
          {/minor$/i.test(k) && typeof v === 'number' ? (
            <Money minor={v} />
          ) : (
            <span className="break-all">{typeof v === 'object' && v !== null ? JSON.stringify(v) : String(v)}</span>
          )}
        </li>
      ))}
    </ul>
  )
}

function ResolveModal({
  target,
  onClose,
  runId,
}: {
  target: { item: ReconciliationItem; action: ResolveAction } | null
  onClose: () => void
  runId: string
}) {
  const queryClient = useQueryClient()
  const [note, setNote] = useState('')
  const resolve = useMutation({
    mutationFn: (vars: { id: ReconciliationItem['id']; action: ResolveAction; note: string }) =>
      api<unknown>(`/api/admin/reconciliation/items/${encodeURIComponent(String(vars.id))}/resolve`, {
        method: 'POST',
        body: { action: vars.action, note: vars.note },
      }),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: reconKeys.run(runId) })
      queryClient.invalidateQueries({ queryKey: reconKeys.summary })
      queryClient.invalidateQueries({ queryKey: reconKeys.runs })
      close()
    },
  })

  const close = () => {
    setNote('')
    resolve.reset()
    onClose()
  }

  const submit = (e: FormEvent) => {
    e.preventDefault()
    if (!target || !note.trim() || resolve.isPending) return
    resolve.mutate({ id: target.item.id, action: target.action, note: note.trim() })
  }

  const noteError = fieldErrors(resolve.error).note
  return (
    <Modal open={!!target} onClose={close} title={target ? ACTION_LABEL[target.action] : ''}>
      {target && (
        <form onSubmit={submit} className="space-y-4">
          <DL
            rows={[
              ['Issue', KIND_LABEL[target.item.kind] ?? target.item.kind],
              ['Bank reference', target.item.bankReference ? <Mono>{target.item.bankReference}</Mono> : '—'],
              ['Bank amount', <Money minor={target.item.bankAmountMinor} />],
              ['Wallet amount', <Money minor={target.item.walletAmountMinor} />],
            ]}
          />
          {target.action === 'POST_MISSING_DEPOSIT' && (
            <Alert tone="warning">
              This posts a BANK_DEPOSIT journal entry crediting the wallet with the bank amount. It is audited and cannot be
              undone (a correction would be a new entry).
            </Alert>
          )}
          <div>
            <label htmlFor="resolve-note" className="block text-sm font-medium text-slate-700">
              Note (required, saved in the audit trail)
            </label>
            <textarea
              id="resolve-note"
              required
              rows={3}
              maxLength={500}
              value={note}
              onChange={(e) => setNote(e.target.value)}
              aria-invalid={noteError ? true : undefined}
              className="mt-1 block w-full rounded-lg border-0 px-3 py-2 text-sm shadow-sm ring-1 ring-inset ring-slate-300 focus:ring-2 focus:ring-indigo-600"
              placeholder="e.g. Bank webhook was dropped; confirmed on bank statement."
              autoFocus
            />
            {noteError && <p className="mt-1 text-xs font-medium text-rose-600">{noteError}</p>}
          </div>
          {resolve.isError && (
            <Alert title={slugOf(resolve.error) === 'wallet-not-found' ? 'No wallet has this virtual account' : undefined}>
              <p>{errorMessage(resolve.error)}</p>
              {slugOf(resolve.error) === 'wallet-not-found' && (
                <p className="mt-1">The deposit cannot be posted. Close the item with “Mark resolved” and explain in the note.</p>
              )}
            </Alert>
          )}
          <div className="flex justify-end gap-3">
            <Button variant="secondary" onClick={close} disabled={resolve.isPending}>
              Cancel
            </Button>
            <Button type="submit" variant={target.action === 'POST_MISSING_DEPOSIT' ? 'danger' : 'primary'} loading={resolve.isPending} disabled={!note.trim()}>
              {ACTION_LABEL[target.action]}
            </Button>
          </div>
        </form>
      )}
    </Modal>
  )
}

export function RunDetail() {
  useTitle('Reconciliation run')
  const { id = '' } = useParams()
  const [target, setTarget] = useState<{ item: ReconciliationItem; action: ResolveAction } | null>(null)

  const q = useQuery({
    queryKey: reconKeys.run(id),
    queryFn: async () => normalizeRunDetail(await api<unknown>(`/api/admin/reconciliation/runs/${encodeURIComponent(id)}`)),
    refetchInterval: (query) => (query.state.data?.status === 'RUNNING' ? 2000 : false),
  })

  const back = (
    <Link to="/admin" className="text-sm font-semibold text-indigo-600 hover:underline">
      ← Reconciliation dashboard
    </Link>
  )

  if (q.isPending) return <Loading />
  if (q.isError)
    return (
      <div className="space-y-4">
        {back}
        <ErrorState
          error={q.error}
          title={statusOf(q.error) === 404 ? 'Run not found' : 'Could not load the run'}
          onRetry={statusOf(q.error) === 404 ? undefined : () => q.refetch()}
        />
      </div>
    )

  const run = q.data
  const items = run.items ?? []
  const open = items.filter((i) => i.status === 'OPEN').length

  return (
    <div className="space-y-6">
      {back}
      <PageHeader
        title={`Run for ${run.businessDate || '—'}`}
        subtitle={<Mono>{run.id}</Mono>}
        actions={
          <div className="flex items-center gap-2">
            {run.superseded && <Badge>Superseded</Badge>}
            <RunStatusBadge status={run.status} />
          </div>
        }
      />

      <Card>
        <div className="grid gap-x-8 sm:grid-cols-2">
          <DL
            rows={[
              ['Trigger', run.trigger || '—'],
              ['Started', formatDateTime(run.startedAt)],
              ['Finished', formatDateTime(run.finishedAt)],
              ['Duration', formatDuration(run.startedAt, run.finishedAt)],
            ]}
          />
          <DL
            rows={[
              ['Matched', run.matchedCount ?? '—'],
              ['Issues', `${run.issueCount ?? items.length} (${open} open)`],
              ['Ledger integrity', <OkBadge ok={run.ledgerOk} okText="Balanced" badText="Imbalance" />],
              ['Wallet vs bank', <OkBadge ok={run.balanceOk} okText="Match" badText="Mismatch" />],
              [
                'Closing balances',
                <span>
                  Bank <Money minor={run.bankClosingMinor} /> · Wallet ledger <Money minor={run.walletSettlementMinor} />
                </span>,
              ],
            ]}
          />
        </div>
        {run.error && (
          <div className="mt-4">
            <Alert title="Run failed">{run.error}</Alert>
          </div>
        )}
      </Card>

      <Card title="Items">
        {items.length === 0 ? (
          <EmptyState title={run.status === 'RUNNING' ? 'Run in progress…' : 'No issues found'}>
            {run.status === 'RUNNING' ? 'This page refreshes automatically.' : 'Every bank transfer matched a wallet deposit.'}
          </EmptyState>
        ) : (
          <div className="-mx-5 overflow-x-auto sm:-mx-6">
            <table className="min-w-full text-sm">
              <thead className="border-b border-slate-200">
                <tr>
                  <Th>Kind</Th>
                  <Th>Reference</Th>
                  <Th right>Bank amount</Th>
                  <Th right>Wallet amount</Th>
                  <Th>Status</Th>
                  <Th>Details</Th>
                  <Th>Actions</Th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-100 align-top">
                {items.map((item) => (
                  <tr key={String(item.id)}>
                    <td className="px-3 py-2 font-medium whitespace-nowrap">{KIND_LABEL[item.kind] ?? item.kind}</td>
                    <td className="px-3 py-2">
                      {item.bankReference ? (
                        <Link className="text-indigo-600 hover:underline" to={`/admin/investigation?q=${encodeURIComponent(item.bankReference)}`}>
                          <Mono>{item.bankReference}</Mono>
                        </Link>
                      ) : item.journalEntryId ? (
                        <Link className="text-indigo-600 hover:underline" to={`/admin/investigation?id=${encodeURIComponent(item.journalEntryId)}`}>
                          <Mono>{item.journalEntryId}</Mono>
                        </Link>
                      ) : (
                        '—'
                      )}
                    </td>
                    <td className="px-3 py-2 text-right">
                      <Money minor={item.bankAmountMinor} />
                    </td>
                    <td className="px-3 py-2 text-right">
                      <Money minor={item.walletAmountMinor} />
                    </td>
                    <td className="px-3 py-2">
                      <ItemStatusBadge status={item.status} />
                    </td>
                    <td className="max-w-xs px-3 py-2 text-slate-600">
                      <Details details={item.details} />
                      {item.status === 'RESOLVED' && (
                        <p className="text-xs text-slate-500">
                          Resolved {formatDateTime(item.resolvedAt)}
                          {item.resolvedBy ? ` by ${item.resolvedBy}` : ''}
                          {item.resolutionNote ? `: “${item.resolutionNote}”` : ''}
                        </p>
                      )}
                      {detailsEntries(item.details).length === 0 && item.status !== 'RESOLVED' && '—'}
                    </td>
                    <td className="px-3 py-2">
                      {item.status === 'OPEN' ? (
                        <div className="flex flex-col gap-2 sm:flex-row">
                          {item.kind === 'MISSING_IN_WALLET' && (
                            <Button className="px-3! py-1! text-xs!" onClick={() => setTarget({ item, action: 'POST_MISSING_DEPOSIT' })}>
                              Post missing deposit
                            </Button>
                          )}
                          <Button variant="secondary" className="px-3! py-1! text-xs!" onClick={() => setTarget({ item, action: 'MARK_RESOLVED' })}>
                            Mark resolved
                          </Button>
                        </div>
                      ) : (
                        <span className="text-xs text-slate-400">—</span>
                      )}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </Card>

      <ResolveModal target={target} onClose={() => setTarget(null)} runId={id} />
    </div>
  )
}
