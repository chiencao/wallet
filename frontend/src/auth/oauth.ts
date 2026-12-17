// nexxo-fp: 0872b836
// Sign-in is OAuth 2 authorization code + PKCE (docs/design.md §3). The wallet backend is the web app's OAuth client
// ("backend for frontend"): /auth/login makes the PKCE verifier and state, the authorization server shows the pages
// below (/signin, /signup, /consent) for one request id (?req=...), and /auth/callback turns the code into the
// HttpOnly session cookies. JavaScript never sees a code verifier or a token.
import { api } from '../api/client'

/** Full-page navigation: start a sign-in, coming back to `path` (a /wallet page) afterwards. */
export function startSignIn(path = '/') {
  const returnTo = '/wallet' + (path.startsWith('/') ? path : '/')
  window.location.assign(`/auth/login?returnTo=${encodeURIComponent(returnTo)}`)
}

type Next = { redirectUrl: string }

/** Password check at the authorization server; it answers with where the browser goes next. */
export async function signInForRequest(requestId: string, email: string, password: string): Promise<void> {
  const next = await api<Next>('/oauth2/login', { method: 'POST', body: { requestId, email, password } })
  window.location.assign(next.redirectUrl)
}

export async function signUpForRequest(requestId: string, email: string, displayName: string, password: string): Promise<void> {
  const next = await api<Next>('/oauth2/signup', { method: 'POST', body: { requestId, email, displayName, password } })
  window.location.assign(next.redirectUrl)
}

export type AuthorizationRequestView = {
  id: string
  clientName: string
  signedInAs: string
  signedInEmail: string
  payment: { merchantName: string; amountMinor: number; currency: string; orderRef: string; status: string } | null
  balanceMinor: number
  vaNumber: string | null
  expiresAt: string
}

export function getAuthorizationRequest(requestId: string) {
  return api<AuthorizationRequestView>(`/oauth2/requests/${encodeURIComponent(requestId)}`)
}

export async function answerAuthorizationRequest(requestId: string, decision: 'approve' | 'deny'): Promise<void> {
  const next = await api<Next>(`/oauth2/requests/${encodeURIComponent(requestId)}/${decision}`, { method: 'POST' })
  window.location.assign(next.redirectUrl)
}

/** The email the client suggested for this request (OIDC login_hint), or null. */
export async function getLoginHint(requestId: string): Promise<string | null> {
  const res = await api<{ loginHint?: string | null }>(`/oauth2/requests/${encodeURIComponent(requestId)}/login-hint`)
  return res.loginHint ?? null
}
