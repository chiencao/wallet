// nexxo-fp: 98e4d1e5
import { useState } from 'react'
import { NavLink, Outlet, useNavigate } from 'react-router-dom'
import { useAuth } from '../auth/AuthContext'

type NavItem = { to: string; label: string; end?: boolean }

function Shell({ brand, nav, tone }: { brand: string; nav: NavItem[]; tone: 'user' | 'admin' }) {
  const { me, logout } = useAuth()
  const navigate = useNavigate()
  const [signingOut, setSigningOut] = useState(false)

  const signOut = async () => {
    setSigningOut(true)
    await logout()
    navigate('/signin', { replace: true })
  }

  const linkClass = ({ isActive }: { isActive: boolean }) =>
    [
      'rounded-md px-3 py-1.5 text-sm font-medium transition',
      isActive
        ? tone === 'admin'
          ? 'bg-slate-700 text-white'
          : 'bg-indigo-50 text-indigo-700'
        : tone === 'admin'
          ? 'text-slate-300 hover:bg-slate-800 hover:text-white'
          : 'text-slate-600 hover:bg-slate-100 hover:text-slate-900',
    ].join(' ')

  return (
    <div className="min-h-screen">
      <a href="#main" className="sr-only focus:not-sr-only focus:absolute focus:left-2 focus:top-2 focus:z-50 focus:rounded focus:bg-white focus:px-3 focus:py-2">
        Skip to content
      </a>
      <header className={tone === 'admin' ? 'bg-slate-900 text-white' : 'border-b border-slate-200 bg-white'}>
        <div className="mx-auto flex max-w-5xl flex-wrap items-center gap-x-6 gap-y-2 px-4 py-3">
          <span className="flex items-center gap-2 text-lg font-bold tracking-tight">
            <span aria-hidden="true" className="grid h-7 w-7 place-items-center rounded-lg bg-indigo-600 text-sm text-white">
              W
            </span>
            {brand}
          </span>
          <nav aria-label="Main" className="order-3 flex w-full gap-1 overflow-x-auto sm:order-none sm:w-auto">
            {nav.map((n) => (
              <NavLink key={n.to} to={n.to} end={n.end} className={linkClass}>
                {n.label}
              </NavLink>
            ))}
          </nav>
          <div className="ml-auto flex items-center gap-3 text-sm">
            <span className={tone === 'admin' ? 'text-slate-300' : 'text-slate-600'} title={me?.email}>
              {me?.displayName}
            </span>
            <button
              type="button"
              onClick={signOut}
              disabled={signingOut}
              className={
                tone === 'admin'
                  ? 'rounded-md px-3 py-1.5 font-medium ring-1 ring-slate-600 hover:bg-slate-800'
                  : 'rounded-md px-3 py-1.5 font-medium text-slate-700 ring-1 ring-slate-300 hover:bg-slate-50'
              }
            >
              {signingOut ? 'Signing out…' : 'Sign out'}
            </button>
          </div>
        </div>
      </header>
      <main id="main" className="mx-auto max-w-5xl px-4 py-8">
        <Outlet />
      </main>
    </div>
  )
}

export function UserLayout() {
  return (
    <Shell
      brand="Wallet"
      tone="user"
      nav={[
        { to: '/', label: 'Home', end: true },
        { to: '/send', label: 'Send' },
        { to: '/activity', label: 'Activity' },
      ]}
    />
  )
}

export function AdminLayout() {
  return (
    <Shell
      brand="Wallet Admin"
      tone="admin"
      nav={[
        { to: '/admin', label: 'Reconciliation', end: false },
        { to: '/admin/investigation', label: 'Investigation' },
      ]}
    />
  )
}
