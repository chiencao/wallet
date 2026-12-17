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

type PublicConfig = { bankUrl: string; demoPassword?: string }

/** Public settings from the wallet server (the bank's website differs locally and on the host). */
export function usePublicConfig() {
  return useQuery({ queryKey: ['config'], queryFn: () => api<PublicConfig>('/api/config'), staleTime: Infinity })
}

/** The bank's top-up page for this wallet: another company's website, so a full page navigation. */
export function bankTopUpUrl(bankUrl: string, vaNumber?: string) {
  return vaNumber ? `${bankUrl}/?va=${encodeURIComponent(vaNumber)}` : `${bankUrl}/`
}

/** {@link bankTopUpUrl} once the config is loaded (undefined until then: the link renders without an href). */
export function useBankTopUpUrl(vaNumber?: string) {
  const config = usePublicConfig()
  return config.data ? bankTopUpUrl(config.data.bankUrl, vaNumber) : undefined
}
