// nexxo-fp: f9c64478
// The authorization server's sign-in page for one request (?req=...). Without a request it starts one
// (/auth/login → /oauth2/authorize → back here with ?req=), unless it shows an error from a failed callback.
import { useEffect, useState, type FormEvent } from 'react'
import { Link, Navigate, useLocation, useSearchParams } from 'react-router-dom'
import { landingFor } from '../auth/landing'
import { usePublicConfig } from '../api/queries'
import { getLoginHint, signInForRequest, startSignIn } from '../auth/oauth'
import { AuthCard } from '../components/AuthCard'
import { useAuth } from '../auth/AuthContext'
import { Alert, Button, Field, Loading } from '../components/ui'
import { errorMessage, fieldErrors, slugOf, statusOf } from '../lib/errors'
import { useTitle } from '../lib/useTitle'

const CALLBACK_ERRORS: Record<string, string> = {
  login_expired: 'Your sign-in took too long or was started in another tab. Please sign in again.',
  login_failed: 'We could not finish signing you in. Please sign in again.',
}

export function SignIn() {
  useTitle('Sign in')
  const { me, loading } = useAuth()
  const demoPassword = usePublicConfig().data?.demoPassword
  const location = useLocation()
  const [params] = useSearchParams()
  const requestId = params.get('req')
  const callbackError = params.get('error')
  const from = (location.state as { from?: string } | null)?.from
  const [email, setEmail] = useState('')
  const [password, setPassword] = useState('')
  const [pending, setPending] = useState(false)
  const [error, setError] = useState<unknown>(null)

  const mustStart = !requestId && !callbackError && !loading && !me
  useEffect(() => {
    if (mustStart) startSignIn(from)
  }, [mustStart, from])

  // The client's login_hint (e.g. the shop's "Shopping as" customer) pre-fills the email; it is only a suggestion.
  useEffect(() => {
    if (!requestId) return
    let cancelled = false
    getLoginHint(requestId)
      .then((hint) => {
        if (!cancelled && hint) setEmail((current) => current || hint)
      })
      .catch(() => undefined)
    return () => {
      cancelled = true
    }
  }, [requestId])

  if (!requestId && me) return <Navigate to={landingFor(me, from)} replace />
  if (!requestId && !callbackError) return <Loading label="Opening sign-in…" />
  if (!requestId)
    return (
      <AuthCard title="Sign in to Wallet">
        <Alert tone="warning">{CALLBACK_ERRORS[callbackError ?? ''] ?? 'Sign-in was not completed. Please try again.'}</Alert>
        <Button className="mt-4 w-full" onClick={() => startSignIn(from)}>
          Sign in
        </Button>
      </AuthCard>
    )

  const submit = async (e: FormEvent) => {
    e.preventDefault()
    setPending(true)
    setError(null)
    try {
      await signInForRequest(requestId, email.trim(), password) // navigates away on success
    } catch (err) {
      setError(err)
      setPending(false)
    }
  }

  const status = statusOf(error)
  const expired = slugOf(error) === 'authorization-request-closed'
  const message =
    status === 401
      ? 'Email or password is incorrect.'
      : status === 429 || status === 423
        ? errorMessage(error, 'Too many sign-in attempts. Please wait a few minutes and try again.')
        : errorMessage(error)
  const fe = fieldErrors(error)

  return (
    <AuthCard title="Sign in to Wallet">
      <form onSubmit={submit} className="space-y-4" noValidate>
        {error != null && (
          <Alert tone={status === 429 || status === 423 || expired ? 'warning' : 'error'}>
            {message}
            {expired && (
              <button type="button" className="ml-1 font-semibold underline" onClick={() => startSignIn()}>
                Start again
              </button>
            )}
          </Alert>
        )}
        <Field label="Email" type="email" autoComplete="username" required value={email} onChange={(e) => setEmail(e.target.value)} error={fe.email} autoFocus />
        <Field
          label="Password"
          type="password"
          autoComplete="current-password"
          required
          value={password}
          onChange={(e) => setPassword(e.target.value)}
          error={fe.password}
        />
        <Button type="submit" className="w-full" loading={pending} disabled={!email || !password}>
          Sign in
        </Button>
      </form>
      <p className="mt-4 text-center text-sm text-slate-600">
        New here?{' '}
        <Link to={`/signup?req=${encodeURIComponent(requestId)}`} className="font-semibold text-indigo-600 hover:underline">
          Create an account
        </Link>
      </p>
      <div className="mt-6 rounded-lg bg-slate-50 p-3 text-xs text-slate-600">
        <p className="font-semibold text-slate-700">Demo accounts</p>
        <p className="mt-1">alice@demo.local · bob@demo.local · seller@demo.local · admin@demo.local</p>
        <p className="mt-1">
          Password: <code className="rounded bg-white px-1 font-mono text-slate-800">{demoPassword ?? 'see the project README'}</code>
        </p>
      </div>
    </AuthCard>
  )
}
