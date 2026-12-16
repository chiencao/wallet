// nexxo-fp: 3ecfded7
// Transaction investigation: search → result list → timeline of everything known about one money movement.
// Deep links: /admin/investigation?q=BNK-...  and  /admin/investigation?id=<journalEntryId>.
// The timeline renders defensively (any field may be missing) since the admin API is built in parallel.
import { useState, type FormEvent, type ReactNode } from 'react'
import { useQuery } from '@tanstack/react-query'
import { Link, useNavigate, useSearchParams } from 'react-router-dom'
import { normalizeSearch, normalizeTimeline, pick, timelineId } from '../../api/admin'
import { api } from '../../api/client'
import type { SearchResult } from '../../api/types'
import { Money, PostingAmount } from '../../components/Amount'
import { Badge, Button, Card, EmptyState, ErrorState, Field, Loading, Mono, PageHeader } from '../../components/ui'
import { statusOf } from '../../lib/errors'
import { formatDateTime } from '../../lib/format'
import { formatUsd, parseAmountToMinor } from '../../lib/money'
import { sumPostings } from '../../lib/transactions'
import { useTitle } from '../../lib/useTitle'
import { Th } from './common'

type Obj = Record<string, unknown>

const humanize = (key: string) =>
  key
    .replace(/_/g, ' ')
    .replace(/([a-z0-9])([A-Z])/g, '$1 $2')
    .replace(/\bMinor\b/i, '')
    .replace(/^./, (c) => c.toUpperCase())
    .trim()

function prettyJson(text: string): string {
  try {
    return JSON.stringify(JSON.parse(text), null, 2)
  } catch {
    return text
  }
}

/** Renders one value according to its key name: money (…Minor), time (…At), booleans, JSON. */
function Value({ k, v }: { k: string; v: unknown }): ReactNode {
  if (v === null || v === undefined || v === '') return <span className="text-slate-400">—</span>
  if (/minor$/i.test(k) && typeof v === 'number') return <Money minor={v} />
  if (/(At|_at|Time|time)$/.test(k) && typeof v === 'string') return <span title={v}>{formatDateTime(v)}</span>
  if (typeof v === 'boolean') return v ? <Badge tone="green">yes</Badge> : <Badge tone="red">no</Badge>
  if (typeof v === 'object')
    return <pre className="max-h-60 overflow-auto rounded bg-slate-50 p-2 font-mono text-xs whitespace-pre-wrap">{JSON.stringify(v, null, 2)}</pre>
  if (/(id|Id|ref|Ref|reference|Reference|key|Key|hash|Hash)$/.test(k)) return <Mono>{String(v)}</Mono>
  return <span className="break-words">{String(v)}</span>
}

function ObjectView({ obj, skip = [] }: { obj: Obj; skip?: string[] }) {
  const entries = Object.entries(obj).filter(([k]) => !skip.includes(k))
  if (entries.length === 0) return <p className="text-sm text-slate-500">No fields.</p>
  return (
    <dl className="divide-y divide-slate-100">
      {entries.map(([k, v]) => (
        <div key={k} className="grid grid-cols-3 gap-4 py-2 text-sm">
          <dt className="text-slate-500">{humanize(k)}</dt>
          <dd className="col-span-2 min-w-0">
            <Value k={k} v={v} />
          </dd>
        </div>
      ))}
    </dl>
  )
}

function Section({ title, count, children }: { title: string; count?: number; children: ReactNode }) {
  return (
    <Card
      title={
        <span className="flex items-center gap-2">
          {title}
          {count !== undefined && <Badge>{count}</Badge>}
        </span>
      }
    >
      {children}
    </Card>
  )
}

function Timeline({ id }: { id: string }) {
  const q = useQuery({
    queryKey: ['admin', 'timeline', id],
    queryFn: async () => normalizeTimeline(await api<unknown>(`/api/admin/transactions/${encodeURIComponent(id)}/timeline`)),
  })
  if (q.isPending) return <Loading label="Loading timeline…" />
  if (q.isError)
    return (
      <ErrorState
        error={q.error}
        title={statusOf(q.error) === 404 ? 'Nothing found for this id' : 'Could not load the timeline'}
        onRetry={statusOf(q.error) === 404 ? undefined : () => q.refetch()}
      />
    )
  const t = q.data
  const postings = t.postings ?? []
  const sum = sumPostings(postings.map((p) => ({ amountMinor: Number(pick(p, 'amountMinor', 'amount_minor')) })))
  const webhooks = t.webhookEvents ?? []
  const audits = t.auditEvents ?? []
  const recon = t.reconciliationItems ?? []
  const nothing = !t.entry && postings.length === 0 && webhooks.length === 0 && !t.paymentIntent && audits.length === 0 && recon.length === 0

  if (nothing) return <EmptyState title="The timeline is empty">The server returned no records for this id.</EmptyState>

  return (
    <div className="space-y-4">
      <Section title="Journal entry">
        {t.entry ? <ObjectView obj={t.entry} skip={['postings']} /> : <p className="text-sm text-slate-500">No journal entry (money did not move in the wallet).</p>}
        {t.idempotency && (
          <div className="mt-4 border-t border-slate-100 pt-3">
            <p className="mb-1 text-xs font-semibold uppercase tracking-wide text-slate-500">Idempotency</p>
            <ObjectView obj={t.idempotency} />
          </div>
        )}
      </Section>

      <Section title="Postings" count={postings.length}>
        {postings.length === 0 ? (
          <p className="text-sm text-slate-500">No postings.</p>
        ) : (
          <div className="-mx-5 overflow-x-auto sm:-mx-6">
            <table className="min-w-full text-sm">
              <thead className="border-b border-slate-200">
                <tr>
                  <Th>Account</Th>
                  <Th right>Amount</Th>
                  <Th right>Balance after</Th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-100">
                {postings.map((p, i) => {
                  const amount = pick<number>(p, 'amountMinor', 'amount_minor')
                  return (
                    <tr key={String(pick(p, 'id') ?? i)}>
                      <td className="px-3 py-2">
                        {String(pick(p, 'account', 'accountLabel', 'accountCode', 'accountType', 'accountId', 'account_id') ?? '—')}
                      </td>
                      <td className="px-3 py-2 text-right">{typeof amount === 'number' ? <PostingAmount minor={amount} /> : '—'}</td>
                      <td className="px-3 py-2 text-right">
                        <Money minor={pick<number>(p, 'balanceAfterMinor', 'balance_after_minor')} />
                      </td>
                    </tr>
                  )
                })}
              </tbody>
            </table>
            <p className={`mt-3 px-5 text-sm sm:px-6 ${sum === 0 ? 'text-emerald-700' : 'text-rose-700'}`}>
              {sum === 0 ? '✓ Entries sum to $0.00' : `✗ Entries sum to ${Number.isNaN(sum) ? '?' : formatUsd(sum)}`}
            </p>
          </div>
        )}
      </Section>

      <Section title="Bank webhook events" count={webhooks.length}>
        {webhooks.length === 0 ? (
          <p className="text-sm text-slate-500">No bank webhook for this transaction.</p>
        ) : (
          <div className="space-y-4">
            {webhooks.map((w, i) => {
              const valid = pick<boolean>(w, 'signatureValid', 'signature_valid')
              const raw = pick<unknown>(w, 'rawBody', 'raw_body')
              return (
                <div key={String(pick(w, 'id', 'eventId') ?? i)} className="rounded-lg ring-1 ring-slate-200">
                  <div className="flex flex-wrap items-center gap-2 border-b border-slate-100 px-3 py-2">
                    <Mono>{String(pick(w, 'eventId', 'event_id') ?? 'event')}</Mono>
                    {valid === true && <Badge tone="green">Signature valid</Badge>}
                    {valid === false && <Badge tone="red">Signature INVALID</Badge>}
                  </div>
                  <div className="px-3">
                    <ObjectView obj={w} skip={['rawBody', 'raw_body', 'signatureValid', 'signature_valid']} />
                  </div>
                  {raw !== undefined && raw !== null && (
                    <div className="border-t border-slate-100 p-3">
                      <p className="mb-1 text-xs font-semibold uppercase tracking-wide text-slate-500">Raw body</p>
                      <pre className="max-h-72 overflow-auto rounded bg-slate-900 p-3 font-mono text-xs text-slate-100">
                        {typeof raw === 'string' ? prettyJson(raw) : JSON.stringify(raw, null, 2)}
                      </pre>
                    </div>
                  )}
                </div>
              )
            })}
          </div>
        )}
      </Section>

      <Section title="Payment intent">
        {t.paymentIntent ? <ObjectView obj={t.paymentIntent} /> : <p className="text-sm text-slate-500">Not a shop payment.</p>}
      </Section>

      <Section title="Audit events" count={audits.length}>
        {audits.length === 0 ? (
          <p className="text-sm text-slate-500">No audit events.</p>
        ) : (
          <ol className="relative space-y-4 border-l border-slate-200 pl-5">
            {audits.map((a, i) => (
              <li key={String(pick(a, 'id') ?? i)}>
                <span aria-hidden="true" className="absolute -left-1.5 mt-1.5 h-3 w-3 rounded-full bg-indigo-500" />
                <p className="text-sm font-medium">
                  {String(pick(a, 'type') ?? 'event')}{' '}
                  <span className="font-normal text-slate-500">
                    · {String(pick(a, 'actorType', 'actor_type') ?? '')} · {formatDateTime(pick<string>(a, 'createdAt', 'created_at'))}
                  </span>
                </p>
                <ObjectView obj={a} skip={['id', 'type', 'actorType', 'actor_type', 'createdAt', 'created_at']} />
              </li>
            ))}
          </ol>
        )}
      </Section>

      <Section title="Reconciliation items" count={recon.length}>
        {recon.length === 0 ? (
          <p className="text-sm text-slate-500">Not flagged by reconciliation.</p>
        ) : (
          <div className="space-y-3">
            {recon.map((r, i) => {
              const runId = pick<string>(r, 'runId', 'run_id')
              return (
                <div key={String(pick(r, 'id') ?? i)} className="rounded-lg p-3 ring-1 ring-slate-200">
                  <ObjectView obj={r} />
                  {runId && (
                    <Link className="mt-2 inline-block text-sm font-semibold text-indigo-600 hover:underline" to={`/admin/reconciliation/runs/${runId}`}>
                      Open reconciliation run →
                    </Link>
                  )}
                </div>
              )
            })}
          </div>
        )}
      </Section>
    </div>
  )
}

function resultTitle(r: SearchResult): string {
  return String(
    r.externalRef ?? r.reference ?? r.bankReference ?? r.orderRef ?? r.eventId ?? r.description ?? r.paymentIntentId ?? r.journalEntryId ?? r.id ?? 'Result',
  )
}

function partiesText(p: unknown): string {
  if (!p) return ''
  if (typeof p === 'string') return p
  if (Array.isArray(p)) return p.map((x) => (typeof x === 'string' ? x : JSON.stringify(x))).join(', ')
  return JSON.stringify(p)
}

export function Investigation() {
  const navigate = useNavigate()
  useTitle('Investigation')
  const [params, setParams] = useSearchParams()
  const id = params.get('id') ?? ''
  const q = params.get('q') ?? ''
  const from = params.get('from') ?? ''
  const to = params.get('to') ?? ''
  const amount = params.get('amount') ?? ''

  const [form, setForm] = useState({ q, from, to, amount })
  const [amountError, setAmountError] = useState<string>()

  const amountMinor = amount ? parseAmountToMinor(amount) : null
  const hasSearch = !!(q || from || to || amount)
  const search = useQuery({
    queryKey: ['admin', 'search', q, from, to, amount],
    enabled: hasSearch && (!amountMinor || amountMinor.ok),
    queryFn: async () => {
      const sp = new URLSearchParams()
      if (q) sp.set('q', q)
      if (from) sp.set('from', from)
      if (to) sp.set('to', to)
      if (amountMinor?.ok) sp.set('amountMinor', String(amountMinor.minor))
      return normalizeSearch(await api<unknown>(`/api/admin/transactions/search?${sp}`))
    },
  })

  const submit = (e: FormEvent) => {
    e.preventDefault()
    if (form.amount.trim()) {
      const p = parseAmountToMinor(form.amount)
      if (!p.ok) {
        setAmountError(p.error)
        return
      }
    }
    setAmountError(undefined)
    const next = new URLSearchParams()
    for (const [k, v] of Object.entries(form)) if (v.trim()) next.set(k, v.trim())
    setParams(next)
  }

  const open = (rid: string) => {
    const next = new URLSearchParams(params)
    next.set('id', rid)
    setParams(next)
  }
  const closeTimeline = () => {
    const next = new URLSearchParams(params)
    next.delete('id')
    setParams(next)
  }

  return (
    <div className="space-y-6">
      <PageHeader title="Transaction investigation" subtitle="Search by bank reference, journal entry id, payment intent id, email or memo." />

      <Card>
        <form onSubmit={submit} className="grid gap-3 sm:grid-cols-6" role="search">
          <Field
            className="sm:col-span-6"
            label="Search"
            type="search"
            placeholder="BNK-20261217-000123, pi_…, entry id, email"
            value={form.q}
            onChange={(e) => setForm({ ...form, q: e.target.value })}
          />
          <Field className="sm:col-span-2" label="From" type="date" value={form.from} onChange={(e) => setForm({ ...form, from: e.target.value })} />
          <Field className="sm:col-span-2" label="To" type="date" value={form.to} onChange={(e) => setForm({ ...form, to: e.target.value })} />
          <Field
            className="sm:col-span-2"
            label="Amount (USD)"
            inputMode="decimal"
            placeholder="50.00"
            value={form.amount}
            onChange={(e) => setForm({ ...form, amount: e.target.value })}
            error={amountError}
          />
          <div className="flex gap-2 sm:col-span-6">
            <Button type="submit">Search</Button>
            {hasSearch && (
              <Button
                variant="ghost"
                onClick={() => {
                  setForm({ q: '', from: '', to: '', amount: '' })
                  setParams(id ? new URLSearchParams({ id }) : new URLSearchParams())
                }}
              >
                Clear
              </Button>
            )}
          </div>
        </form>
      </Card>

      <div className={`grid gap-6 ${id ? 'lg:grid-cols-5' : ''}`}>
        {(hasSearch || !id) && (
          <div className={id ? 'lg:col-span-2' : ''}>
            <Card title="Results">
              {!hasSearch ? (
                <EmptyState title="Search to start">Enter a reference, id or amount above.</EmptyState>
              ) : search.isPending ? (
                <Loading label="Searching…" />
              ) : search.isError ? (
                <ErrorState error={search.error} onRetry={() => search.refetch()} />
              ) : search.data.length === 0 ? (
                <EmptyState title="No matches">Try another reference or widen the dates.</EmptyState>
              ) : (
                <ul className="-mx-2 divide-y divide-slate-100">
                  {search.data.map((r, i) => {
                    const rid = timelineId(r)
                    const runLink = r.kind === 'RECONCILIATION_ITEM' && r.id ? `/admin/reconciliation/runs/${r.id}` : ''
                    const selected = rid && rid === id
                    return (
                      <li key={`${rid}-${i}`}>
                        <button
                          type="button"
                          disabled={!rid && !runLink}
                          title={!rid && !runLink ? 'Not posted to the ledger: no timeline' : undefined}
                          onClick={() => (runLink ? navigate(runLink) : open(rid))}
                          aria-current={selected || undefined}
                          className={`flex w-full items-start justify-between gap-3 rounded-lg px-2 py-3 text-left transition hover:bg-slate-50 disabled:cursor-not-allowed ${
                            selected ? 'bg-indigo-50' : ''
                          }`}
                        >
                          <span className="min-w-0">
                            <span className="block truncate font-mono text-sm">{resultTitle(r)}</span>
                            <span className="block text-xs text-slate-500">
                              {[r.kind, r.type].filter(Boolean).join(' · ') || 'Match'} · {formatDateTime(r.createdAt)}
                              {r.status ? ` · ${r.status}` : ''}
                              {r.memo ? ` · “${r.memo}”` : ''}
                            </span>
                            {!!r.parties && <span className="block truncate text-xs text-slate-500">{partiesText(r.parties)}</span>}
                          </span>
                          <span className="shrink-0 text-sm font-semibold">
                            <Money minor={r.amountMinor} />
                          </span>
                        </button>
                      </li>
                    )
                  })}
                </ul>
              )}
            </Card>
          </div>
        )}

        {id && (
          <div className={hasSearch ? 'lg:col-span-3' : ''}>
            <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
              <h2 className="text-lg font-semibold">
                Timeline <Mono>{id}</Mono>
              </h2>
              <Button variant="ghost" onClick={closeTimeline}>
                Close
              </Button>
            </div>
            <Timeline id={id} />
          </div>
        )}
      </div>
    </div>
  )
}
