// nexxo-fp: 08a5d159
import { expect, request as playwrightRequest, type APIRequestContext, type APIResponse } from '@playwright/test'

// Seeded demo accounts (backend Flyway seed; password = app.demo.password).
export const DEMO_PASSWORD = 'DemoPass-2026!'
export const ADMIN = 'admin@demo.local'
export const SELLER = 'seller@demo.local'
export const BOB = 'bob@demo.local'

/** Password for users created by the suite: 12+ characters, not a common password. */
export const PASSWORD = 'e2e correct horse battery'

export type User = { email: string; displayName: string; password: string }

/** Unique per run and per call, so tests are repeatable on a database that persists between runs. */
export function uniqueUser(label: string): User {
  const id = `${Date.now().toString(36)}${Math.random().toString(36).slice(2, 6)}`
  return { email: `${label}-${id}@e2e.local`, displayName: `E2E ${label} ${id}`, password: PASSWORD }
}

const sleep = (ms: number) => new Promise((r) => setTimeout(r, ms))

/**
 * Sends the request again while the app answers 429 (sign-in and sign-up are limited to 10 per minute per IP, and
 * every test runs from the same container IP). Waits for the Retry-After seconds the app returns.
 */
export async function withRateLimitRetry(send: () => Promise<APIResponse>): Promise<APIResponse> {
  for (let attempt = 0; ; attempt++) {
    const res = await send()
    if (res.status() !== 429 || attempt >= 15) return res
    const wait = Number(res.headers()['retry-after'] ?? '7')
    await sleep((Number.isFinite(wait) ? wait : 7) * 1000 + 300)
  }
}

async function cookie(req: APIRequestContext, name: string): Promise<string | undefined> {
  const state = await req.storageState()
  return state.cookies.find((c) => c.name === name)?.value
}

/** CSRF header for POSTs to /api/** (XSRF-TOKEN cookie → X-XSRF-TOKEN header, like the SPA does). */
export async function csrfHeaders(req: APIRequestContext): Promise<Record<string, string>> {
  let token = await cookie(req, 'XSRF-TOKEN')
  if (!token) {
    await req.get('/api/auth/csrf')
    token = await cookie(req, 'XSRF-TOKEN')
  }
  expect(token, 'XSRF-TOKEN cookie').toBeTruthy()
  return { 'X-XSRF-TOKEN': decodeURIComponent(token!) }
}

export async function post(req: APIRequestContext, path: string, data?: unknown, headers: Record<string, string> = {}) {
  return req.post(path, { data, headers: { ...(await csrfHeaders(req)), ...headers } })
}

/**
 * Sign-in is OAuth code + PKCE run by the wallet backend (docs/design.md §3): GET /auth/login follows the redirects
 * to the sign-in page (/wallet/signin?req=...); the page's API answers with the callback URL, which sets the session
 * cookies. Pass `page.request` (or `context.request`) so the cookies land in the browser context: the next
 * page.goto('/wallet/') is then signed in.
 */
async function startSignIn(req: APIRequestContext): Promise<string> {
  const res = await req.get('/auth/login')
  const requestId = new URL(res.url()).searchParams.get('req')
  expect(requestId, `sign-in page URL ${res.url()}`).toBeTruthy()
  return requestId!
}

/** Follows the sign-in page API's redirectUrl: the callback redeems the code and sets the session cookies. */
async function finishSignIn(req: APIRequestContext, page: APIResponse): Promise<void> {
  const { redirectUrl } = await page.json()
  const res = await req.get(redirectUrl)
  expect(res.ok(), `callback ${res.url()}`).toBe(true)
}

export async function apiSignUp(req: APIRequestContext, user: User): Promise<void> {
  const res = await withRateLimitRetry(async () => post(req, '/oauth2/signup', { requestId: await startSignIn(req), ...user }))
  expect(res.status(), `sign up ${user.email}: ${await res.text()}`).toBe(201)
  await finishSignIn(req, res)
}

export async function apiSignIn(req: APIRequestContext, email: string, password: string): Promise<APIResponse> {
  // A context already signed in at the wallet would skip the password (sign-in session): end it first.
  if (await cookie(req, 'wallet_sso')) await post(req, '/api/auth/logout')
  const res = await withRateLimitRetry(async () => post(req, '/oauth2/login', { requestId: await startSignIn(req), email, password }))
  if (res.status() === 200) await finishSignIn(req, res)
  return res
}

export async function apiSignInOk(req: APIRequestContext, email: string, password: string): Promise<void> {
  const res = await apiSignIn(req, email, password)
  expect(res.status(), `sign in ${email}: ${await res.text()}`).toBe(200)
}

export type Wallet = { accountId: string; vaNumber: string; currency: string; balanceMinor: number }

export async function getWallet(req: APIRequestContext): Promise<Wallet> {
  const res = await req.get('/api/wallet')
  expect(res.status()).toBe(200)
  return res.json()
}

/** A request context with no cookies (anonymous caller), or with the given raw Cookie header. */
export async function newApiContext(baseURL: string, cookieHeader?: string): Promise<APIRequestContext> {
  return playwrightRequest.newContext({ baseURL, extraHTTPHeaders: cookieHeader ? { Cookie: cookieHeader } : {} })
}
