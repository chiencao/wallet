// nexxo-fp: df4b32a0
import { useState, type FormEvent } from 'react'
import { Link, Navigate, useLocation, useNavigate } from 'react-router-dom'
import { useAuth } from '../auth/AuthContext'
import { Alert, Button, Field } from '../components/ui'
import { errorMessage, fieldErrors } from '../lib/errors'
import { EMAIL_RE } from '../lib/format'
import { useTitle } from '../lib/useTitle'
import { landingFor } from '../auth/landing'
import { AuthCard } from '../components/AuthCard'

const MIN_PASSWORD = 12

export function SignUp() {
  useTitle('Create account')
  const { me, signup } = useAuth()
  const navigate = useNavigate()
  const location = useLocation()
  const from = (location.state as { from?: string } | null)?.from
  const [email, setEmail] = useState('')
  const [displayName, setDisplayName] = useState('')
  const [password, setPassword] = useState('')
  const [pending, setPending] = useState(false)
  const [error, setError] = useState<unknown>(null)
  const [local, setLocal] = useState<Record<string, string>>({})

  if (me) return <Navigate to={landingFor(me, from)} replace />

  const validate = () => {
    const errs: Record<string, string> = {}
    if (!EMAIL_RE.test(email.trim())) errs.email = 'Enter a valid email address'
    if (!displayName.trim()) errs.displayName = 'Enter your name'
    else if (displayName.trim().length > 100) errs.displayName = 'Use at most 100 characters'
    if (password.length < MIN_PASSWORD) errs.password = `Use at least ${MIN_PASSWORD} characters`
    else if (password.length > 128) errs.password = 'Use at most 128 characters'
    return errs
  }

  const submit = async (e: FormEvent) => {
    e.preventDefault()
    const errs = validate()
    setLocal(errs)
    if (Object.keys(errs).length) return
    setPending(true)
    setError(null)
    try {
      const user = await signup(email.trim(), displayName.trim(), password)
      navigate(landingFor(user, from), { replace: true })
    } catch (err) {
      setError(err)
      setPending(false)
    }
  }

  const fe = { ...fieldErrors(error), ...local }
  const showGeneral = error != null && Object.keys(fieldErrors(error)).length === 0

  return (
    <AuthCard title="Create your wallet" subtitle="A USD wallet with a virtual bank account.">
      <form onSubmit={submit} className="space-y-4" noValidate>
        {showGeneral && <Alert>{errorMessage(error)}</Alert>}
        {error != null && !showGeneral && <Alert>{errorMessage(error, 'Please fix the fields below.')}</Alert>}
        <Field label="Email" type="email" autoComplete="email" required value={email} onChange={(e) => setEmail(e.target.value)} error={fe.email} autoFocus />
        <Field
          label="Display name"
          autoComplete="name"
          required
          maxLength={100}
          value={displayName}
          onChange={(e) => setDisplayName(e.target.value)}
          error={fe.displayName}
          hint="Shown to people who send you money."
        />
        <Field
          label="Password"
          type="password"
          autoComplete="new-password"
          required
          minLength={MIN_PASSWORD}
          maxLength={128}
          value={password}
          onChange={(e) => setPassword(e.target.value)}
          error={fe.password}
          hint={`At least ${MIN_PASSWORD} characters. A short phrase is easy to remember and hard to guess.`}
        />
        <Button type="submit" className="w-full" loading={pending}>
          Create account
        </Button>
      </form>
      <p className="mt-4 text-center text-sm text-slate-600">
        Already have an account?{' '}
        <Link to="/signin" state={location.state} className="font-semibold text-indigo-600 hover:underline">
          Sign in
        </Link>
      </p>
    </AuthCard>
  )
}
