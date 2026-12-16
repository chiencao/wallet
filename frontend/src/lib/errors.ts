// nexxo-fp: f4678072
import { ApiError } from '../api/client'

/** True when the request never got an HTTP answer (offline, DNS, connection reset): safe to retry with the same key. */
export function isNetworkError(e: unknown): boolean {
  return !(e instanceof ApiError)
}

/** Text to show the user: the problem+json `detail` when the server sent one. */
export function errorMessage(e: unknown, fallback = 'Something went wrong. Please try again.'): string {
  if (e instanceof ApiError) {
    const p = e.problem
    if (p.detail) return p.detail
    if (p.title) return p.title
    if (p.status === 401) return 'Your session has expired. Please sign in again.'
    if (p.status === 403) return 'You do not have access to this page.'
    if (p.status === 404) return 'Not found.'
    if (p.status >= 500) return 'The server had a problem. Please try again.'
    return fallback
  }
  if (e instanceof TypeError) return 'Network problem: check your connection and try again.'
  return fallback
}

/** problem.errors[] → { field: message } (first message per field). */
export function fieldErrors(e: unknown): Record<string, string> {
  const out: Record<string, string> = {}
  if (e instanceof ApiError) {
    for (const err of e.problem.errors ?? []) {
      if (err.field && !(err.field in out)) out[err.field] = err.message
    }
  }
  return out
}

export function statusOf(e: unknown): number | undefined {
  return e instanceof ApiError ? e.problem.status : undefined
}

export function slugOf(e: unknown): string | undefined {
  return e instanceof ApiError ? e.slug : undefined
}
