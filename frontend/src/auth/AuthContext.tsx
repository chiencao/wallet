// nexxo-fp: f8001b4d
import { createContext, useContext, type ReactNode } from 'react'
import { useQuery, useQueryClient } from '@tanstack/react-query'
import { api, ApiError } from '../api/client'
import type { Me } from '../api/types'

// Sign-in itself is a redirect flow (auth/oauth.ts): this context only knows who is signed in and how to log out.
type AuthState = {
  me: Me | null
  loading: boolean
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

  const value: AuthState = {
    me: data ?? null,
    loading: isLoading,
    logout: async () => {
      // Revokes the access token, the refresh family and the authorization server's sign-in session.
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
