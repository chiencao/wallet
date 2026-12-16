// nexxo-fp: f8001b4d
import { createContext, useContext, type ReactNode } from 'react'
import { useQuery, useQueryClient } from '@tanstack/react-query'
import { api, ApiError } from '../api/client'
import type { Me } from '../api/types'

type AuthState = {
  me: Me | null
  loading: boolean
  login: (email: string, password: string) => Promise<Me>
  signup: (email: string, displayName: string, password: string) => Promise<Me>
  logout: () => Promise<void>
}

const AuthContext = createContext<AuthState | null>(null)

export function AuthProvider({ children }: { children: ReactNode }) {
  const queryClient = useQueryClient()
  const { data, isLoading } = useQuery({
    queryKey: ['me'],
    queryFn: () =>
      api<Me>('/api/me').catch((e) => {
        if (e instanceof ApiError && e.problem.status === 401) return null
        throw e
      }),
    staleTime: 60_000,
  })

  const afterSignIn = async (path: string, body: unknown) => {
    const result = await api<{ user: Me }>(path, { method: 'POST', body })
    // Drop other users' cached data, but keep the ['me'] query: clear() would detach the useQuery above from
    // the cache, so the new user would never reach the UI (bug found by the browser smoke test).
    queryClient.removeQueries({ predicate: (q) => q.queryKey[0] !== 'me' })
    queryClient.setQueryData(['me'], result.user)
    return result.user
  }

  const value: AuthState = {
    me: data ?? null,
    loading: isLoading,
    login: (email, password) => afterSignIn('/api/auth/login', { email, password }),
    signup: (email, displayName, password) => afterSignIn('/api/auth/signup', { email, displayName, password }),
    logout: async () => {
      await api<void>('/api/auth/logout', { method: 'POST' }).catch(() => undefined)
      queryClient.removeQueries({ predicate: (q) => q.queryKey[0] !== 'me' })
      queryClient.setQueryData(['me'], null)
    },
  }
  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>
}

export function useAuth(): AuthState {
  const ctx = useContext(AuthContext)
  if (!ctx) throw new Error('useAuth outside AuthProvider')
  return ctx
}
