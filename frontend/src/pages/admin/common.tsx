// nexxo-fp: 81c8b997
import type { ReactNode } from 'react'
import { Badge, type BadgeTone } from '../../components/ui'

const RUN_TONE: Record<string, BadgeTone> = { CLEAN: 'green', ISSUES: 'amber', FAILED: 'red', RUNNING: 'blue' }
export function RunStatusBadge({ status }: { status?: string | null }) {
  if (!status) return <Badge>—</Badge>
  return <Badge tone={RUN_TONE[status] ?? 'gray'}>{status === 'RUNNING' ? 'Running…' : status}</Badge>
}

const ITEM_TONE: Record<string, BadgeTone> = { OPEN: 'amber', RESOLVED: 'green' }
export function ItemStatusBadge({ status }: { status?: string | null }) {
  return <Badge tone={ITEM_TONE[status ?? ''] ?? 'gray'}>{status ?? '—'}</Badge>
}

export function OkBadge({ ok, okText = 'OK', badText = 'Problem' }: { ok?: boolean | null; okText?: string; badText?: string }) {
  if (ok === null || ok === undefined) return <Badge>Unknown</Badge>
  return ok ? <Badge tone="green">✓ {okText}</Badge> : <Badge tone="red">✗ {badText}</Badge>
}

export function Th({ children, right = false }: { children: ReactNode; right?: boolean }) {
  return (
    <th scope="col" className={`px-3 py-2 text-xs font-medium uppercase tracking-wide text-slate-500 ${right ? 'text-right' : 'text-left'}`}>
      {children}
    </th>
  )
}
