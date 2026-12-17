// nexxo-fp: 9f9f9986
// Fetch wrapper for the wallet API.
// - Cookies carry the tokens (HttpOnly; JavaScript never sees them).
// - CSRF: reads the XSRF-TOKEN cookie and sends X-XSRF-TOKEN on state-changing requests.
// - Money POSTs pass an Idempotency-Key (create it once per user action, reuse it on retry).
// - On 401 it tries POST /api/auth/refresh once, then repeats the request.

export type Problem = {
  type?: string
  title?: string
  status: number
  detail?: string
  errors?: { field: string; message: string }[]
}

export class ApiError extends Error {
  readonly problem: Problem
  constructor(problem: Problem) {
    super(problem.detail ?? problem.title ?? `HTTP ${problem.status}`)
    this.problem = problem
  }
  /** "/problems/insufficient-funds" → "insufficient-funds" */
  get slug(): string | undefined {
    return this.problem.type?.split('/').pop()
  }
}

function readCookie(name: string): string | undefined {
  return document.cookie
    .split('; ')
    .find((c) => c.startsWith(`${name}=`))
    ?.split('=')[1]
}

let csrfReady: Promise<void> | null = null
async function ensureCsrf(): Promise<void> {
  if (readCookie('XSRF-TOKEN')) return
  csrfReady ??= fetch('/api/auth/csrf', { credentials: 'same-origin' }).then(() => undefined)
  await csrfReady
  csrfReady = null
}

type Options = { method?: string; body?: unknown; idempotencyKey?: string; retryOn401?: boolean }

export async function api<T>(path: string, options: Options = {}): Promise<T> {
  const method = options.method ?? 'GET'
  const headers: Record<string, string> = { Accept: 'application/json' }
  if (method !== 'GET') {
    await ensureCsrf()
    headers['X-XSRF-TOKEN'] = decodeURIComponent(readCookie('XSRF-TOKEN') ?? '')
  }
  if (options.body !== undefined) headers['Content-Type'] = 'application/json'
  if (options.idempotencyKey) headers['Idempotency-Key'] = options.idempotencyKey

  const response = await fetch(path, {
    method,
    headers,
    credentials: 'same-origin',
    body: options.body === undefined ? undefined : JSON.stringify(options.body),
  })

  if (response.status === 401 && options.retryOn401 !== false && !path.startsWith('/api/auth/') && !path.startsWith('/oauth2/')) {
    if (await refreshOnce()) return api<T>(path, { ...options, retryOn401: false })
  }
  if (!response.ok) {
    let problem: Problem = { status: response.status }
    try {
      problem = { ...(await response.json()), status: response.status }
    } catch {
      /* not JSON */
    }
    throw new ApiError(problem)
  }
  if (response.status === 204) return undefined as T
  const text = await response.text()
  return (text ? JSON.parse(text) : undefined) as T
}

/**
 * UUID v4 for Idempotency-Key. crypto.randomUUID exists only in secure contexts (https or localhost); fall back to
 * crypto.getRandomValues, which is available everywhere, so plain-http hosts work too.
 */
export function newIdempotencyKey(): string {
  if (typeof crypto.randomUUID === 'function') return crypto.randomUUID()
  const b = crypto.getRandomValues(new Uint8Array(16))
  b[6] = (b[6] & 0x0f) | 0x40 // version 4
  b[8] = (b[8] & 0x3f) | 0x80 // RFC 4122 variant
  const h = Array.from(b, (x) => x.toString(16).padStart(2, '0')).join('')
  return `${h.slice(0, 8)}-${h.slice(8, 12)}-${h.slice(12, 16)}-${h.slice(16, 20)}-${h.slice(20)}`
}

// One refresh at a time: when several requests get 401 together (e.g. the dashboard after an idle period), they all
// wait for the same POST /api/auth/refresh. Two parallel refreshes would present the same refresh token twice, which
// the server treats as token theft and revokes the session (found by the independent review).
let refreshInFlight: Promise<boolean> | null = null
function refreshOnce(): Promise<boolean> {
  refreshInFlight ??= api<void>('/api/auth/refresh', { method: 'POST', retryOn401: false })
    .then(
      () => true,
      () => false,
    )
    .finally(() => {
      refreshInFlight = null
    })
  return refreshInFlight
}
