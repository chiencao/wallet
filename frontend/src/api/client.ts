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

  if (response.status === 401 && options.retryOn401 !== false && !path.startsWith('/api/auth/')) {
    const refreshed = await api<void>('/api/auth/refresh', { method: 'POST', retryOn401: false }).then(
      () => true,
      () => false,
    )
    if (refreshed) return api<T>(path, { ...options, retryOn401: false })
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

export const newIdempotencyKey = () => crypto.randomUUID()
