// nexxo-fp: 4800ddf5
import type { ReactNode } from 'react'
import { Navigate, useLocation } from 'react-router-dom'
import type { Role } from '../api/types'
import { useAuth } from './AuthContext'

/** Client-side guard for UX only; the API enforces RBAC. Sends users to the home page of their own role. */
export function RequireRole({ role, children }: { role: Role; children: ReactNode }) {
  const { me, loading } = useAuth()
  const location = useLocation()
  if (loading) return <p className="p-8 text-slate-500">Loading…</p>
  if (!me) return <Navigate to="/signin" replace state={{ from: location.pathname + location.search }} />
  if (me.role !== role) return <Navigate to={me.role === 'ADMIN' ? '/admin' : '/'} replace />
  return <>{children}</>
}
