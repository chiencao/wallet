// nexxo-fp: f9c64478
import { useState, type FormEvent } from 'react'
import { Link, Navigate, useLocation, useNavigate } from 'react-router-dom'
import { landingFor } from '../auth/landing'
import { AuthCard } from '../components/AuthCard'
import { useAuth } from '../auth/AuthContext'
import { Alert, Button, Field } from '../components/ui'
import { errorMessage, fieldErrors, statusOf } from '../lib/errors'
import { useTitle } from '../lib/useTitle'

export function SignIn() {
  useTitle('Sign in')
  const { me, login } = useAuth()
  const navigate = useNavigate()
  const location = useLocation()
  const from = (location.state as { from?: string } | null)?.from
  const [email, setEmail] = useState('')
  const [password, setPassword] = useState('')
  const [pending, setPending] = useState(false)
  const [error, setError] = useState<unknown>(null)

  if (me) return <Navigate to={landingFor(me, from)} replace />

  const submit = async (e: FormEvent) => {
    e.preventDefault()
    setPending(true)
    setError(null)
    try {
      const user = await login(email.trim(), password)
      navigate(landingFor(user, from), { replace: true })
    } catch (err) {
      setError(err)
      setPending(false)
    }
  }

  const status = statusOf(error)
  const message =
    status === 401
      ? 'Email or password is incorrect.'
      : status === 429 || status === 423
        ? errorMessage(error, 'Too many sign-in attempts. Please wait a few minutes and try again.')
        : errorMessage(error)
  const fe = fieldErrors(error)

  return (
    <AuthCard title="Sign in to Wallet" subtitle={from && from !== '/' ? 'Sign in to continue.' : undefined}>
      <form onSubmit={submit} className="space-y-4" noValidate>
        {error != null && <Alert tone={status === 429 || status === 423 ? 'warning' : 'error'}>{message}</Alert>}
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
        <Link to="/signup" state={location.state} className="font-semibold text-indigo-600 hover:underline">
          Create an account
        </Link>
      </p>
      <div className="mt-6 rounded-lg bg-slate-50 p-3 text-xs text-slate-600">
        <p className="font-semibold text-slate-700">Demo accounts</p>
        <p className="mt-1">alice@demo.local · bob@demo.local · seller@demo.local · admin@demo.local</p>
        <p className="mt-1">
          The password is shown on the{' '}
          <a href="/" className="font-medium text-indigo-600 hover:underline">
            portal page
          </a>
          .
        </p>
      </div>
    </AuthCard>
  )
}
