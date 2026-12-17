// nexxo-fp: e1080128
// Types mirror the API contract in docs/design.md §6. Amounts are integer cents.
// Fields marked optional are not spelled out in §6; the UI renders them defensively (see agent-log of the frontend agent).

export type Role = 'USER' | 'ADMIN'
export type Me = { id: string; email: string; displayName: string; role: Role }
export type Wallet = { accountId: string; vaNumber: string; currency: 'USD'; balanceMinor: number }
export type TransactionType = 'TRANSFER' | 'BANK_DEPOSIT' | 'PAYMENT' | 'ADJUSTMENT'
export type TransactionItem = {
  id: string
  type: TransactionType
  direction: 'IN' | 'OUT'
  amountMinor: number
  counterparty?: string
  memo?: string
  balanceAfterMinor: number
  createdAt: string
}
export type Page<T> = { items: T[]; nextCursor?: string | null }

/** One ledger line of a journal entry (GET /api/transactions/{id} → postings[]). */
export type Posting = {
  id?: number | string
  accountId?: string
  /** Human label, e.g. "Alice Smith (wallet)" or "BANK_SETTLEMENT". Any of these may be sent. */
  account?: string
  accountLabel?: string
  accountType?: string
  accountCode?: string
  amountMinor: number
  balanceAfterMinor?: number | null
}
export type TransactionDetail = TransactionItem & { postings?: Posting[] }

export type Recipient = { displayName: string; emailMasked: string }

/** POST /api/transfers → 201 (200 on replay): the transaction at the top level, same shape as GET /api/transactions/{id}. */
export type TransferResponse = TransactionDetail

export type PaymentStatus = 'CREATED' | 'SUCCEEDED' | 'EXPIRED'
export type PaymentView = {
  id: string
  merchantName: string
  amountMinor: number
  orderRef: string
  status: PaymentStatus
  expiresAt: string
  merchantReturnUrl: string // back to the merchant's site (its return page shows the order status)
}
export type ConfirmResponse = { status: PaymentStatus; redirectUrl: string }

// ---- Admin ----
export type RunStatus = 'RUNNING' | 'CLEAN' | 'ISSUES' | 'FAILED'
export type ReconciliationRun = {
  id: string
  businessDate: string
  trigger: 'SCHEDULED' | 'EXTERNAL' | 'MANUAL' | string
  status: RunStatus | string
  startedAt?: string
  finishedAt?: string | null
  matchedCount?: number
  issueCount?: number
  ledgerOk?: boolean | null
  balanceOk?: boolean | null
  error?: string | null
  superseded?: boolean
  /** Bank closing balance for the business date, and the wallet's view of it (both compared by the balance check). */
  bankClosingMinor?: number | null
  walletSettlementMinor?: number | null
}
export type ItemKind = 'MISSING_IN_WALLET' | 'MISSING_IN_BANK' | 'AMOUNT_MISMATCH' | 'LEDGER_IMBALANCE' | 'BALANCE_MISMATCH'
export type ReconciliationItem = {
  id: number | string
  kind: ItemKind | string
  bankReference?: string | null
  journalEntryId?: string | null
  bankAmountMinor?: number | null
  walletAmountMinor?: number | null
  status: 'OPEN' | 'RESOLVED' | string
  /** Object from the reconciliation backend (e.g. {vaNumber, amountMinor}); a string is accepted too. */
  details?: unknown
  resolutionNote?: string | null
  resolvedBy?: string | null
  resolvedAt?: string | null
}
export type RunDetail = ReconciliationRun & { items?: ReconciliationItem[] }
export type ReconciliationSummary = {
  lastRun?: ReconciliationRun | null
  openIssues?: number
  ledgerOk?: boolean | null
  balanceOk?: boolean | null
  /** Sum of user wallets = -balance(BANK_SETTLEMENT). */
  walletBalanceMinor?: number | null
  /** Bank pooled account closing balance. */
  bankBalanceMinor?: number | null
  bankClosingDate?: string | null
  /** Live -balance(BANK_SETTLEMENT) right now. */
  liveSettlementMinor?: number | null
}
export type ResolveAction = 'POST_MISSING_DEPOSIT' | 'MARK_RESOLVED'

export type SearchResult = {
  id?: string
  journalEntryId?: string | null
  kind?: string
  type?: string
  reference?: string | null
  bankReference?: string | null
  paymentIntentId?: string | null
  externalRef?: string | null
  orderRef?: string | null
  eventId?: string | null
  parties?: unknown
  status?: string | null
  amountMinor?: number | null
  memo?: string | null
  description?: string | null
  createdAt?: string | null
}

/** GET /api/admin/transactions/{id}/timeline. Everything optional: rendered defensively. */
export type Timeline = {
  entry?: Record<string, unknown> | null
  postings?: Record<string, unknown>[] | null
  idempotency?: Record<string, unknown> | null
  webhookEvent?: Record<string, unknown> | null
  webhookEvents?: Record<string, unknown>[] | null
  paymentIntent?: Record<string, unknown> | null
  auditEvents?: Record<string, unknown>[] | null
  reconciliationItems?: Record<string, unknown>[] | null
}
