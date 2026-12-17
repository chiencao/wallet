// nexxo-fp: cc0bb5b9
import { Route, Routes } from 'react-router-dom'
import { RequireRole } from './auth/RequireRole'
import { AdminLayout, UserLayout } from './components/Layouts'
import { Activity } from './pages/Activity'
import { Dashboard } from './pages/Dashboard'
import { NotFound } from './pages/NotFound'
import { Consent } from './pages/Consent'
import { Send } from './pages/Send'
import { SignIn } from './pages/SignIn'
import { SignUp } from './pages/SignUp'
import { TransactionDetail } from './pages/TransactionDetail'
import { Investigation } from './pages/admin/Investigation'
import { ReconDashboard } from './pages/admin/ReconDashboard'
import { RunDetail } from './pages/admin/RunDetail'

// Routes are relative to /wallet/ (BrowserRouter basename). Pages: docs/design.md §8.
export default function App() {
  return (
    <Routes>
      <Route path="/signin" element={<SignIn />} />
      <Route path="/signup" element={<SignUp />} />
      <Route path="/consent" element={<Consent />} />

      <Route
        element={
          <RequireRole role="USER">
            <UserLayout />
          </RequireRole>
        }
      >
        <Route path="/" element={<Dashboard />} />
        <Route path="/send" element={<Send />} />
        <Route path="/activity" element={<Activity />} />
        <Route path="/activity/:id" element={<TransactionDetail />} />
      </Route>

      <Route
        element={
          <RequireRole role="ADMIN">
            <AdminLayout />
          </RequireRole>
        }
      >
        <Route path="/admin" element={<ReconDashboard />} />
        <Route path="/admin/reconciliation/runs/:id" element={<RunDetail />} />
        <Route path="/admin/investigation" element={<Investigation />} />
      </Route>

      <Route path="*" element={<NotFound />} />
    </Routes>
  )
}
