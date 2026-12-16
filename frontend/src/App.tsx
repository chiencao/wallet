// nexxo-fp: cc0bb5b9
import { Navigate, Route, Routes } from 'react-router-dom'
import { RequireRole } from './auth/RequireRole'
import { Placeholder } from './components/Placeholder'

// Routes are relative to /wallet/ (BrowserRouter basename). Pages: docs/design.md §8.
export default function App() {
  return (
    <Routes>
      <Route path="/signin" element={<Placeholder title="Sign in" />} />
      <Route path="/signup" element={<Placeholder title="Sign up" />} />

      <Route path="/" element={<RequireRole role="USER"><Placeholder title="Dashboard" /></RequireRole>} />
      <Route path="/send" element={<RequireRole role="USER"><Placeholder title="Send money" /></RequireRole>} />
      <Route path="/activity" element={<RequireRole role="USER"><Placeholder title="Activity" /></RequireRole>} />
      <Route path="/activity/:id" element={<RequireRole role="USER"><Placeholder title="Transaction" /></RequireRole>} />
      <Route path="/pay/:paymentId" element={<RequireRole role="USER"><Placeholder title="Pay" /></RequireRole>} />

      <Route path="/admin" element={<RequireRole role="ADMIN"><Placeholder title="Reconciliation" /></RequireRole>} />
      <Route path="/admin/reconciliation/runs/:id" element={<RequireRole role="ADMIN"><Placeholder title="Reconciliation run" /></RequireRole>} />
      <Route path="/admin/investigation" element={<RequireRole role="ADMIN"><Placeholder title="Transaction investigation" /></RequireRole>} />

      <Route path="*" element={<Navigate to="/" replace />} />
    </Routes>
  )
}
