// nexxo-fp: e1080128
// Types mirror the API contract in docs/design.md §6. Amounts are integer cents.

export type Role = 'USER' | 'ADMIN'
export type Me = { id: string; email: string; displayName: string; role: Role }
export type Wallet = { accountId: string; vaNumber: string; currency: 'USD'; balanceMinor: number }
export type TransactionItem = {
  id: string
  type: 'TRANSFER' | 'BANK_DEPOSIT' | 'PAYMENT' | 'ADJUSTMENT'
  direction: 'IN' | 'OUT'
  amountMinor: number
  counterparty?: string
  memo?: string
  balanceAfterMinor: number
  createdAt: string
}
export type Page<T> = { items: T[]; nextCursor?: string }
