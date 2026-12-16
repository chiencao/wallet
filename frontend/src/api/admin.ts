// nexxo-fp: b44a12dc
// Admin API helpers. The admin backend is built in parallel, so responses are normalised defensively here
// (camelCase per design §6; snake_case and wrapped shapes accepted too) and pages stay simple.
import type { Page, ReconciliationItem, ReconciliationRun, ReconciliationSummary, RunDetail, SearchResult, Timeline } from './types'

type Obj = Record<string, unknown>
const isObj = (v: unknown): v is Obj => typeof v === 'object' && v !== null && !Array.isArray(v)

/** First defined value among several key spellings. */
export function pick<T = unknown>(o: unknown, ...names: string[]): T | undefined {
  if (!isObj(o)) return undefined
  for (const n of names) if (o[n] !== undefined) return o[n] as T
  return undefined
}

/** `[...]`, `{items:[...]}`, `{content:[...]}` or `{runs:[...]}` → array. */
export function asList<T>(v: unknown, ...extraKeys: string[]): { items: T[]; nextCursor?: string } {
  if (Array.isArray(v)) return { items: v as T[] }
  if (isObj(v)) {
    for (const k of ['items', 'content', 'results', ...extraKeys]) {
      if (Array.isArray(v[k])) return { items: v[k] as T[], nextCursor: (pick<string>(v, 'nextCursor', 'next_cursor') ?? undefined) || undefined }
    }
  }
  return { items: [] }
}

export function normalizeRun(r: unknown): ReconciliationRun {
  return {
    id: String(pick(r, 'id', 'runId') ?? ''),
    businessDate: String(pick(r, 'businessDate', 'business_date') ?? ''),
    trigger: String(pick(r, 'trigger', 'triggerType') ?? ''),
    status: String(pick(r, 'status') ?? ''),
    startedAt: pick(r, 'startedAt', 'started_at'),
    finishedAt: pick(r, 'finishedAt', 'finished_at'),
    matchedCount: pick(r, 'matchedCount', 'matched_count', 'matched'),
    issueCount: pick(r, 'issueCount', 'issue_count', 'issues'),
    ledgerOk: pick(r, 'ledgerOk', 'ledger_ok'),
    balanceOk: pick(r, 'balanceOk', 'balance_ok'),
    error: pick(r, 'error'),
    superseded: pick(r, 'superseded'),
    bankClosingMinor: pick(r, 'bankClosingMinor', 'bank_closing_minor'),
    walletSettlementMinor: pick(r, 'walletSettlementMinor', 'wallet_settlement_minor'),
  }
}

export function normalizeItem(i: unknown): ReconciliationItem {
  return {
    id: pick(i, 'id') as number | string,
    kind: String(pick(i, 'kind') ?? ''),
    bankReference: pick(i, 'bankReference', 'bank_reference', 'reference'),
    journalEntryId: pick(i, 'journalEntryId', 'journal_entry_id'),
    bankAmountMinor: pick(i, 'bankAmountMinor', 'bank_amount_minor'),
    walletAmountMinor: pick(i, 'walletAmountMinor', 'wallet_amount_minor'),
    status: String(pick(i, 'status') ?? ''),
    details: pick(i, 'details', 'detail', 'description'),
    resolutionNote: pick(i, 'resolutionNote', 'resolution_note'),
    resolvedBy: pick(i, 'resolvedBy', 'resolved_by'),
    resolvedAt: pick(i, 'resolvedAt', 'resolved_at'),
  }
}

/**
 * Summary (reconciliation agent): `{lastRun, openIssues, ledgerOk, balanceOk, settlementBalanceMinor (live),
 * bankClosingMinor, bankClosingDate}`. The wallet-vs-bank tile shows the two numbers the last run compared
 * (lastRun.walletSettlementMinor vs lastRun.bankClosingMinor); without them it falls back to the live
 * settlement balance, shown as the bank's view (-balance(BANK_SETTLEMENT), positive).
 */
export function normalizeSummary(s: unknown): ReconciliationSummary {
  const last = pick(s, 'lastRun', 'last_run')
  const lastRun = isObj(last) ? normalizeRun(last) : null
  const liveSettlement = pick<number>(s, 'settlementBalanceMinor', 'settlement_balance_minor')
  const liveWalletView = typeof liveSettlement === 'number' ? Math.abs(liveSettlement) : undefined
  return {
    lastRun,
    openIssues: pick(s, 'openIssues', 'open_issues', 'openIssueCount'),
    ledgerOk: pick(s, 'ledgerOk', 'ledger_ok') ?? lastRun?.ledgerOk,
    balanceOk: pick(s, 'balanceOk', 'balance_ok') ?? lastRun?.balanceOk,
    walletBalanceMinor: lastRun?.walletSettlementMinor ?? pick(s, 'walletBalanceMinor') ?? liveWalletView,
    bankBalanceMinor: lastRun?.bankClosingMinor ?? pick(s, 'bankClosingMinor', 'bankBalanceMinor'),
    bankClosingDate: pick(s, 'bankClosingDate', 'bank_closing_date') ?? lastRun?.businessDate,
    liveSettlementMinor: liveWalletView,
  }
}

/** Run detail: `{...run, items}` or `{run, items}`. */
export function normalizeRunDetail(d: unknown): RunDetail {
  const runObj = isObj(pick(d, 'run')) ? pick(d, 'run') : d
  const items = asList<unknown>(pick(d, 'items') ?? pick(runObj, 'items') ?? []).items
  return { ...normalizeRun(runObj), items: items.map(normalizeItem) }
}

export function normalizeRuns(v: unknown): Page<ReconciliationRun> {
  const { items, nextCursor } = asList<unknown>(v, 'runs')
  return { items: items.map(normalizeRun), nextCursor }
}

export function normalizeSearch(v: unknown): SearchResult[] {
  return asList<SearchResult>(v, 'matches').items.filter(isObj)
}

/** Only posted movements (JOURNAL_ENTRY) have a timeline; unposted intents/webhooks/recon items do not. */
export const timelineId = (r: SearchResult) =>
  !r.kind || r.kind === 'JOURNAL_ENTRY' ? (r.journalEntryId ?? r.id ?? '') : (r.journalEntryId ?? '')

/** Item `details` is an object (e.g. {vaNumber, amountMinor, ...}) or a string. */
export function detailsEntries(details: unknown): [string, unknown][] {
  if (details === null || details === undefined || details === '') return []
  if (isObj(details)) return Object.entries(details)
  return [['', details]]
}

export function normalizeTimeline(v: unknown): Timeline {
  const o = isObj(v) ? v : {}
  const list = (x: unknown) => (Array.isArray(x) ? x.filter(isObj) : isObj(x) ? [x] : null)
  const obj = (x: unknown) => (isObj(x) ? x : null)
  return {
    entry: obj(pick(o, 'entry', 'journalEntry', 'journal_entry')),
    postings: list(pick(o, 'postings') ?? pick(pick(o, 'entry', 'journalEntry'), 'postings')),
    idempotency: obj(pick(o, 'idempotency')),
    webhookEvents: list(pick(o, 'webhookEvents', 'webhookEvent', 'webhook_events', 'webhook_event', 'bankWebhookEvents')),
    paymentIntent: obj(pick(o, 'paymentIntent', 'payment_intent')),
    auditEvents: list(pick(o, 'auditEvents', 'audit_events', 'audit')),
    reconciliationItems: list(pick(o, 'reconciliationItems', 'reconciliation_items', 'reconItems')),
  }
}

export const reconKeys = {
  summary: ['admin', 'recon', 'summary'] as const,
  runs: ['admin', 'recon', 'runs'] as const,
  run: (id: string) => ['admin', 'recon', 'run', id] as const,
}
