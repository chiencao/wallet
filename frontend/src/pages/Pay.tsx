// nexxo-fp: 7490a424
// Hosted checkout page for a shop payment intent. The confirm call is idempotent on the payment id (design §6:
// "repeat → same result"), so a retry after a network error, or a second click, never charges twice.
import { useRef, useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useParams } from 'react-router-dom'
import { api } from '../api/client'
import { keys, useBankTopUpUrl, useWallet } from '../api/queries'
import type { ConfirmResponse, PaymentView } from '../api/types'
import { Alert, Badge, Button, ButtonAnchor, Card, DL, ErrorState, Loading, Mono } from '../components/ui'
import { errorMessage, isNetworkError, slugOf, statusOf } from '../lib/errors'
import { formatDateTime } from '../lib/format'
import { formatUsd } from '../lib/money'
import { useTitle } from '../lib/useTitle'

export function Pay() {
  useTitle('Pay')
  const { paymentId = '' } = useParams()
  const queryClient = useQueryClient()
  const wallet = useWallet()
  const topUpUrl = useBankTopUpUrl(wallet.data?.vaNumber)
  const inFlight = useRef(false)
  const [openedAt] = useState(() => Date.now())

  const payment = useQuery({
    queryKey: ['payment', paymentId],
    queryFn: () => api<PaymentView>(`/api/payments/${encodeURIComponent(paymentId)}`),
  })

  const confirm = useMutation({
    mutationFn: () => api<ConfirmResponse>(`/api/payments/${encodeURIComponent(paymentId)}/confirm`, { method: 'POST' }),
    onSuccess: (res) => {
      queryClient.invalidateQueries({ queryKey: keys.wallet })
      queryClient.invalidateQueries({ queryKey: keys.transactions })
      if (res?.redirectUrl) window.location.assign(res.redirectUrl) // the shop's return page (full navigation)
    },
    onError: (e) => {
      if (slugOf(e) === 'payment-expired' || statusOf(e) === 410) queryClient.invalidateQueries({ queryKey: ['payment', paymentId] })
    },
    onSettled: () => {
      inFlight.current = false
    },
  })

  const pay = () => {
    if (inFlight.current) return
    inFlight.current = true
    confirm.mutate()
  }

  if (payment.isPending) return <Loading label="Loading payment…" />
  if (payment.isError)
    return (
      <div className="mx-auto max-w-md space-y-4">
        <ErrorState
          error={payment.error}
          title={statusOf(payment.error) === 404 ? 'Payment not found' : 'Could not load the payment'}
          onRetry={statusOf(payment.error) === 404 ? undefined : () => payment.refetch()}
        />
        {/* The merchant is unknown here (the payment did not load): go to the wallet instead. */}
        <ButtonAnchor href="/wallet/" variant="secondary">
          Go to my wallet
        </ButtonAnchor>
      </div>
    )

  const p = payment.data
  const expired = p.status === 'EXPIRED' || (p.status === 'CREATED' && new Date(p.expiresAt).getTime() < openedAt) || slugOf(confirm.error) === 'payment-expired'
  const paid = p.status === 'SUCCEEDED'
  const insufficient = slugOf(confirm.error) === 'insufficient-funds'
  const shortBy = wallet.data && wallet.data.balanceMinor < p.amountMinor ? p.amountMinor - wallet.data.balanceMinor : 0
  const redirecting = confirm.isSuccess
  const errSlug = slugOf(confirm.error)
  // Errors that another click cannot fix (insufficient funds can: top up in another tab, then try again).
  const fatal = confirm.isError && !isNetworkError(confirm.error) && (statusOf(confirm.error) ?? 0) < 500 && !insufficient
  const errorTitle =
    errSlug === 'cannot-pay-own-merchant'
      ? "You can't pay your own shop"
      : errSlug === 'payment-already-completed'
        ? 'This order was already paid'
        : 'Payment not completed'

  return (
    <div className="mx-auto max-w-md">
      <Card>
        <p className="text-sm text-slate-500">Pay to</p>
        <h1 className="text-xl font-semibold">{p.merchantName}</h1>
        <p className="mt-4 text-4xl font-bold tabular-nums">{formatUsd(p.amountMinor)}</p>
        <div className="mt-4">
          <DL
            rows={[
              ['Order', <Mono>{p.orderRef}</Mono>],
              [
                'Status',
                paid ? <Badge tone="green">Paid</Badge> : expired ? <Badge tone="gray">Expired</Badge> : <Badge tone="blue">Awaiting payment</Badge>,
              ],
              ['Expires', formatDateTime(p.expiresAt)],
              ['Pay from', wallet.data ? `Your wallet (balance ${formatUsd(wallet.data.balanceMinor)})` : 'Your wallet'],
            ]}
          />
        </div>

        <div className="mt-4 space-y-3">
          {expired && !paid && (
            <Alert tone="warning" title="This payment has expired">
              Go back to the shop and start the checkout again.
            </Alert>
          )}
          {paid && !redirecting && <Alert tone="success">This order is already paid. You can return to the shop.</Alert>}
          {redirecting && <Alert tone="success">Payment successful. Taking you back to the shop…</Alert>}
          {insufficient && (
            <Alert title="Not enough money in your wallet">
              <p>{errorMessage(confirm.error)}</p>
              <p className="mt-1">
                <a className="font-semibold underline" href={topUpUrl}>
                  Top up at bank
                </a>{' '}
                then come back to this page to pay.
              </p>
            </Alert>
          )}
          {!insufficient && !expired && !paid && shortBy > 0 && !confirm.isError && (
            <Alert tone="warning">
              Your balance is {formatUsd(shortBy)} short.{' '}
              <a className="font-semibold underline" href={topUpUrl}>
                Top up at bank
              </a>
            </Alert>
          )}
          {confirm.isError && !insufficient && !(expired && slugOf(confirm.error) === 'payment-expired') && (
            <Alert tone={isNetworkError(confirm.error) ? 'warning' : 'error'} title={errorTitle}>
              <p>{errorMessage(confirm.error)}</p>
              {isNetworkError(confirm.error) && <p className="mt-1">Trying again is safe: you will be charged at most once.</p>}
            </Alert>
          )}
        </div>

        <div className="mt-6 flex flex-wrap justify-end gap-3">
          {/* Back to the merchant's own site: its return page asks the wallet for the status. */}
          <ButtonAnchor href={p.merchantReturnUrl} variant="secondary">
            {paid || expired ? 'Back to shop' : 'Cancel'}
          </ButtonAnchor>
          {!expired && !fatal && (
            <Button onClick={pay} loading={confirm.isPending || redirecting}>
              {paid ? 'Return to shop' : confirm.isError ? 'Try again' : `Pay ${formatUsd(p.amountMinor)}`}
            </Button>
          )}
        </div>
      </Card>
      <p className="mt-4 text-center text-xs text-slate-500">You will be sent back to {p.merchantName} after paying.</p>
    </div>
  )
}
