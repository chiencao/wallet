// nexxo-fp: e4754b99
import type { Posting, TransactionItem, TransactionType } from '../api/types'

export const TYPE_LABEL: Record<TransactionType, string> = {
  TRANSFER: 'Transfer',
  BANK_DEPOSIT: 'Bank top-up',
  PAYMENT: 'Payment',
  ADJUSTMENT: 'Adjustment',
}

export const typeLabel = (t: string) => TYPE_LABEL[t as TransactionType] ?? t

/** "From Bob Smith" / "To Gadget Hub" / "Top-up from bank". */
export function describe(t: TransactionItem): string {
  if (t.counterparty) return t.direction === 'IN' ? `From ${t.counterparty}` : `To ${t.counterparty}`
  if (t.type === 'BANK_DEPOSIT') return 'Top-up from bank'
  return typeLabel(t.type)
}

export function postingAccount(p: Posting): string {
  return p.account ?? p.accountLabel ?? p.accountCode ?? p.accountType ?? p.accountId ?? '—'
}

/** Sum of posting amounts in integer cents (0 for a balanced journal entry). NaN if any amount is not a safe integer. */
export function sumPostings(postings: Pick<Posting, 'amountMinor'>[]): number {
  return postings.reduce((acc, p) => acc + (Number.isSafeInteger(p.amountMinor) ? p.amountMinor : Number.NaN), 0)
}
