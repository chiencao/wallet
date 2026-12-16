// nexxo-fp: deddcbff
import { ButtonLink } from '../components/ui'
import { useAuth } from '../auth/AuthContext'
import { useTitle } from '../lib/useTitle'

export function NotFound() {
  useTitle('Page not found')
  const { me } = useAuth()
  return (
    <main className="mx-auto max-w-lg p-8 text-center">
      <p className="text-sm font-semibold text-indigo-600">404</p>
      <h1 className="mt-2 text-2xl font-semibold">Page not found</h1>
      <p className="mt-2 text-slate-500">The page you are looking for does not exist.</p>
      <ButtonLink to={me?.role === 'ADMIN' ? '/admin' : '/'} className="mt-6">
        Go home
      </ButtonLink>
    </main>
  )
}
