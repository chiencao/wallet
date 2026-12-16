// nexxo-fp: 1ce1e0d7
import type { Me } from '../api/types'

/** Where to go after sign-in: ADMIN → /admin; USER → the page they came from (never an admin page) or /. */
export function landingFor(me: Me, from: unknown): string {
  if (me.role === 'ADMIN') return '/admin'
  if (typeof from === 'string' && from.startsWith('/') && !from.startsWith('//') && !from.startsWith('/admin') && !from.startsWith('/sign')) return from
  return '/'
}
