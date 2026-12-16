// nexxo-fp: 2f88d645
import { describe, expect, it } from 'vitest'
import { normalizeRunDetail, normalizeRuns, normalizeSummary, normalizeTimeline } from './admin'

describe('admin response normalisation', () => {
  it('accepts camelCase and snake_case summaries', () => {
    expect(normalizeSummary({ openIssues: 2, ledgerOk: true, balanceOk: false }).openIssues).toBe(2)
    const s = normalizeSummary({ open_issues: 1, ledger_ok: true, last_run: { id: 'r1', business_date: '2026-12-16', status: 'CLEAN' } })
    expect(s.openIssues).toBe(1)
    expect(s.lastRun?.businessDate).toBe('2026-12-16')
  })
  it('accepts runs as array or page', () => {
    expect(normalizeRuns([{ id: 'a' }]).items).toHaveLength(1)
    expect(normalizeRuns({ items: [{ id: 'a' }], nextCursor: 'c' }).nextCursor).toBe('c')
  })
  it('accepts run detail flat or wrapped', () => {
    expect(normalizeRunDetail({ id: 'r', items: [{ id: 1, kind: 'MISSING_IN_WALLET', status: 'OPEN' }] }).items).toHaveLength(1)
    expect(normalizeRunDetail({ run: { id: 'r' }, items: [{ id: 1 }] }).id).toBe('r')
  })
  it('turns a single webhook event into a list and tolerates missing parts', () => {
    const t = normalizeTimeline({ webhookEvent: { eventId: 'e1', signatureValid: true } })
    expect(t.webhookEvents).toHaveLength(1)
    expect(t.entry).toBeNull()
    expect(normalizeTimeline(null).postings).toBeNull()
  })
})
