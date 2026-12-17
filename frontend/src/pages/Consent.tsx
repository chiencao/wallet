// nexxo-fp: a8b94cdf
// The authorization server's consent page: a merchant (via its pushed authorization request) asks to charge the
// signed-in user's wallet. Approve → the wallet issues a one-time code and sends the browser back to the merchant,
// whose server redeems it (with its PKCE verifier) and charges. No money moves on this page.
import { useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { useSearchParams } from 'react-router-dom'
import { bankTopUpUrl, usePublicConfig } from '../api/queries'
import { answerAuthorizationRequest, getAuthorizationRequest } from '../auth/oauth'
import { AuthCard } from '../components/AuthCard'
import { Alert, Button, DL, ErrorState, Loading, Mono } from '../components/ui'
import { errorMessage, slugOf, statusOf } from '../lib/errors'
import { formatDateTime } from '../lib/format'
import { formatUsd } from '../lib/money'
import { useTitle } from '../lib/useTitle'

export function Consent() {
  useTitle('Approve payment')
  const [params] = useSearchParams()
  const requestId = params.get('req') ?? ''
  const config = usePublicConfig()
  const [pending, setPending] = useState<'approve' | 'deny' | null>(null)
  const [error, setError] = useState<unknown>(null)

  const request = useQuery({
    queryKey: ['authorization-request', requestId],
    queryFn: () => getAuthorizationRequest(requestId),
    enabled: requestId !== '',
    retry: false,
  })

  const answer = async (decision: 'approve' | 'deny') => {
    if (pending) return
    setPending(decision)
    setError(null)
    try {
      await answerAuthorizationRequest(requestId, decision) // navigates back to the merchant
    } catch (e) {
      setError(e)
      setPending(null)
      if (slugOf(e) === 'insufficient-funds') request.refetch()
    }
  }

  if (!requestId || request.isError) {
    const closed = slugOf(request.error) === 'authorization-request-closed' || !requestId
    return (
      <AuthCard title="Approve payment">
        {closed ? (
          <Alert tone="warning" title="This payment request is no longer open">
            It was already answered or has expired. Go back to the shop and check out again.
          </Alert>
        ) : (
          <ErrorState
            error={request.error}
            title={statusOf(request.error) === 401 ? 'Your wallet sign-in has ended' : 'Could not load the payment'}
            onRetry={() => request.refetch()}
          />
        )}
      </AuthCard>
    )
  }
  if (request.isPending) return <Loading label="Loading payment…" />

  const r = request.data
  const p = r.payment
  if (!p) return <Loading label="Loading payment…" />
  const shortBy = r.balanceMinor < p.amountMinor ? p.amountMinor - r.balanceMinor : 0
  const topUpUrl = config.data ? bankTopUpUrl(config.data.bankUrl, r.vaNumber ?? undefined) : undefined
  const errSlug = slugOf(error)

  return (
    <AuthCard title={`${r.clientName} asks to charge your wallet`}>
      <p className="text-4xl font-bold tabular-nums">{formatUsd(p.amountMinor)}</p>
      <div className="mt-4">
        <DL
          rows={[
            ['Pay to', p.merchantName],
            ['Order', <Mono>{p.orderRef}</Mono>],
            ['From', `${r.signedInAs} (${r.signedInEmail})`],
            ['Balance', formatUsd(r.balanceMinor)],
            ['Open until', formatDateTime(r.expiresAt)],
          ]}
        />
      </div>
      <div className="mt-4 space-y-3">
        {shortBy > 0 && (
          <Alert tone="warning" title="Not enough money in your wallet">
            <p>Your balance is {formatUsd(shortBy)} short.</p>
            <p className="mt-1">
              <a className="font-semibold underline" href={topUpUrl} target="_blank" rel="noreferrer">
                Top up at bank
              </a>{' '}
              (opens a new tab), then{' '}
              <button type="button" className="font-semibold underline" onClick={() => request.refetch()}>
                check my balance again
              </button>
              .
            </p>
          </Alert>
        )}
        {errSlug === 'reauthentication-required' && (
          <Alert tone="warning" title="Sign in again to approve">
            <p>A payment needs a recent sign-in.</p>
            <p className="mt-1">
              <a className="font-semibold underline" href={`/wallet/signin?req=${encodeURIComponent(requestId)}`}>
                Sign in again
              </a>{' '}
              and you will come back to this payment.
            </p>
          </Alert>
        )}
        {error != null && errSlug !== 'insufficient-funds' && errSlug !== 'reauthentication-required' && (
          <Alert>{errorMessage(error)}</Alert>
        )}
      </div>
      <p className="mt-4 text-xs text-slate-500">
        Approving lets {r.clientName} charge exactly this amount, once. Nothing is charged until it does.
      </p>
      <div className="mt-6 flex flex-wrap justify-end gap-3">
        <Button variant="secondary" onClick={() => answer('deny')} loading={pending === 'deny'} disabled={pending !== null}>
          Cancel
        </Button>
        <Button onClick={() => answer('approve')} loading={pending === 'approve'} disabled={pending !== null || shortBy > 0}>
          Approve {formatUsd(p.amountMinor)}
        </Button>
      </div>
    </AuthCard>
  )
}
