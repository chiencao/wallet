// nexxo-fp: 2c40c590
// Shared TanStack Query hooks for the user site.
import { useInfiniteQuery, useQuery } from '@tanstack/react-query'
import { api } from './client'
import type { Page, TransactionItem, Wallet } from './types'

export const keys = {
  wallet: ['wallet'] as const,
  transactions: ['transactions'] as const,
  transaction: (id: string) => ['transaction', id] as const,
}

export function useWallet() {
  return useQuery({ queryKey: keys.wallet, queryFn: () => api<Wallet>('/api/wallet') })
}

export function useRecentTransactions(limit = 5) {
  return useQuery({
    queryKey: [...keys.transactions, 'recent', limit],
    queryFn: () => api<Page<TransactionItem>>(`/api/transactions?limit=${limit}`),
  })
}

export function useTransactionsPaged(limit = 20) {
  return useInfiniteQuery({
    queryKey: [...keys.transactions, 'paged', limit],
    initialPageParam: '' as string,
    queryFn: ({ pageParam }) =>
      api<Page<TransactionItem>>(
        `/api/transactions?limit=${limit}${pageParam ? `&cursor=${encodeURIComponent(pageParam)}` : ''}`,
      ),
    getNextPageParam: (last) => last.nextCursor || undefined,
  })
}

/** Bank simulator top-up page for this wallet (full page navigation: it is outside the SPA). */
export const bankTopUpUrl = (vaNumber?: string) => (vaNumber ? `/bank?va=${encodeURIComponent(vaNumber)}` : '/bank')
