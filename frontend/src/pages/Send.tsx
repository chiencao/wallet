// nexxo-fp: 10ac83f3
// Send money: Form → Review → Receipt.
// Safe retry: the Idempotency-Key is created ONCE when the user enters Review and kept until the transfer is done or
// the user goes back to edit it. A double click sends once (ref guard + disabled button); a network error or 5xx is
// retried with the SAME key, so the server returns the first result instead of moving money twice.
import { useEffect, useRef, useState, type FormEvent, type ReactNode } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Link } from 'react-router-dom'
import { api, newIdempotencyKey } from '../api/client'
import { keys, useBankTopUpUrl, useWallet } from '../api/queries'
import type { Recipient, TransactionItem, TransferResponse } from '../api/types'
import { useAuth } from '../auth/AuthContext'
import { Alert, Button, ButtonLink, Card, DL, Field, Mono, PageHeader } from '../components/ui'
import { errorMessage, fieldErrors, isNetworkError, slugOf, statusOf } from '../lib/errors'
import { EMAIL_RE } from '../lib/format'
import { formatUsd, parseAmountToMinor } from '../lib/money'
import { useTitle } from '../lib/useTitle'

const MEMO_MAX = 140

type Draft = { email: string; recipient: Recipient; amountMinor: number; memo: string }

function useDebounced<T>(value: T, ms: number): T {
  const [v, setV] = useState(value)
  useEffect(() => {
    const id = setTimeout(() => setV(value), ms)
    return () => clearTimeout(id)
  }, [value, ms])
  return v
}

/** Friendly heading for known problem slugs; the server's `detail` is shown under it. */
function transferErrorTitle(e: unknown): string {
  switch (slugOf(e)) {
    case 'insufficient-funds':
      return 'Not enough money in your wallet'
    case 'recipient-not-found':
    case 'unknown-recipient':
      return 'Recipient not found'
    case 'self-transfer':
      return "You can't send money to yourself"
    case 'validation':
    case 'invalid-amount':
      return 'Please check the transfer details'
    case 'idempotency-key-reused':
      return 'This transfer was changed after it was submitted'
    default:
      return 'Transfer failed'
  }
}

/** Errors where retrying with the same key is safe and useful (no answer, server error, or still in progress). */
const retryable = (e: unknown) => isNetworkError(e) || (statusOf(e) ?? 0) >= 500 || statusOf(e) === 409

export function Send() {
  useTitle('Send money')
  const { me } = useAuth()
  const queryClient = useQueryClient()
  const wallet = useWallet()
  const topUpUrl = useBankTopUpUrl(wallet.data?.vaNumber)

  const [step, setStep] = useState<'form' | 'review' | 'receipt'>('form')
  const [email, setEmail] = useState('')
  const [amountText, setAmountText] = useState('')
  const [memo, setMemo] = useState('')
  const [errors, setErrors] = useState<Record<string, string>>({})
  const [draft, setDraft] = useState<Draft | null>(null)
  const [idempotencyKey, setIdempotencyKey] = useState<string | null>(null)
  const [result, setResult] = useState<TransactionItem | null>(null)
  const inFlight = useRef(false)

  // Recipient lookup (debounced while typing; immediate on blur).
  const [lookupNow, setLookupNow] = useState('')
  const debounced = useDebounced(email.trim().toLowerCase(), 400)
  const lookupEmail = lookupNow === email.trim().toLowerCase() ? lookupNow : debounced
  const isSelf = !!me && lookupEmail === me.email.toLowerCase()
  const recipientQuery = (address: string) => ({
    queryKey: ['recipient', address],
    queryFn: () => api<Recipient>(`/api/recipients?email=${encodeURIComponent(address)}`),
    staleTime: 60_000,
  })
  const lookup = useQuery({ ...recipientQuery(lookupEmail), enabled: EMAIL_RE.test(lookupEmail) && !isSelf })
  const [checking, setChecking] = useState(false)

  const transfer = useMutation({
    mutationFn: (vars: { draft: Draft; key: string }) =>
      api<TransferResponse>('/api/transfers', {
        method: 'POST',
        idempotencyKey: vars.key,
        body: { recipientEmail: vars.draft.email, amountMinor: vars.draft.amountMinor, memo: vars.draft.memo || undefined },
      }),
    onSuccess: (res) => {
      const tx: TransactionItem = res
      setResult(tx)
      setStep('receipt')
      setIdempotencyKey(null)
      queryClient.invalidateQueries({ queryKey: keys.wallet })
      queryClient.invalidateQueries({ queryKey: keys.transactions })
    },
    onSettled: () => {
      inFlight.current = false
    },
  })

  const toReview = async (e: FormEvent) => {
    e.preventDefault()
    if (checking) return
    const errs: Record<string, string> = {}
    const normalized = email.trim().toLowerCase()
    setLookupNow(normalized)
    const parsed = parseAmountToMinor(amountText)
    if (!parsed.ok) errs.amountMinor = parsed.error
    if (memo.length > MEMO_MAX) errs.memo = `Use at most ${MEMO_MAX} characters`
    let recipient: Recipient | undefined
    if (!EMAIL_RE.test(normalized)) errs.recipientEmail = 'Enter the recipient’s email address'
    else if (me && normalized === me.email.toLowerCase()) errs.recipientEmail = "You can't send money to yourself"
    else {
      setChecking(true)
      try {
        recipient = await queryClient.fetchQuery(recipientQuery(normalized))
      } catch (err) {
        errs.recipientEmail = statusOf(err) === 404 ? 'No wallet user has this email' : errorMessage(err)
      } finally {
        setChecking(false)
      }
    }
    setErrors(errs)
    if (Object.keys(errs).length || !parsed.ok || !recipient) return
    setDraft({ email: normalized, recipient, amountMinor: parsed.minor, memo: memo.trim() })
    setIdempotencyKey(newIdempotencyKey()) // one key per reviewed transfer
    transfer.reset()
    setStep('review')
  }

  const confirm = () => {
    if (!draft || !idempotencyKey || inFlight.current) return
    inFlight.current = true
    transfer.mutate({ draft, key: idempotencyKey })
  }

  const backToEdit = () => {
    // Server-side field errors (if any) go next to the fields.
    setErrors(fieldErrors(transfer.error))
    setIdempotencyKey(null) // the body may change: a new key will be made on the next Review
    transfer.reset()
    setStep('form')
  }

  const startOver = () => {
    setEmail('')
    setAmountText('')
    setMemo('')
    setErrors({})
    setDraft(null)
    setResult(null)
    transfer.reset()
    setStep('form')
  }

  if (step === 'receipt' && draft && result) {
    const newBalance = typeof result.balanceAfterMinor === 'number' ? result.balanceAfterMinor : wallet.data?.balanceMinor
    return (
      <div className="mx-auto max-w-lg">
        <Card>
          <div className="text-center">
            <span aria-hidden="true" className="mx-auto grid h-12 w-12 place-items-center rounded-full bg-emerald-100 text-2xl text-emerald-600">
              ✓
            </span>
            <h1 className="mt-3 text-xl font-semibold">Money sent</h1>
            <p className="mt-1 text-3xl font-bold tabular-nums">{formatUsd(draft.amountMinor)}</p>
            <p className="text-slate-500">to {draft.recipient.displayName}</p>
          </div>
          <div className="mt-6">
            <DL
              rows={[
                ['Recipient', `${draft.recipient.displayName} (${draft.recipient.emailMasked || draft.email})`],
                ['Memo', draft.memo || '—'],
                ['New balance', newBalance === undefined ? '—' : formatUsd(newBalance)],
                ['Transaction ID', result.id ? <Link to={`/activity/${result.id}`} className="text-indigo-600 hover:underline"><Mono>{result.id}</Mono></Link> : '—'],
              ]}
            />
          </div>
          <div className="mt-6 flex flex-wrap justify-center gap-3">
            <ButtonLink to="/">Done</ButtonLink>
            <Button variant="secondary" onClick={startOver}>
              Send more
            </Button>
          </div>
        </Card>
      </div>
    )
  }

  if (step === 'review' && draft) {
    const err = transfer.error
    const canRetry = transfer.isError && retryable(err)
    return (
      <div className="mx-auto max-w-lg">
        <PageHeader title="Review transfer" subtitle="Check the details before you send. Transfers cannot be undone." />
        <Card>
          <div className="text-center">
            <p className="text-sm text-slate-500">You send</p>
            <p className="text-4xl font-bold tabular-nums">{formatUsd(draft.amountMinor)}</p>
            <p className="mt-1 text-slate-600">
              to <span className="font-semibold">{draft.recipient.displayName}</span>{' '}
              <span className="text-slate-400">({draft.recipient.emailMasked || draft.email})</span>
            </p>
          </div>
          <div className="mt-6">
            <DL
              rows={[
                ['Memo', draft.memo || '—'],
                ['Fee', '$0.00'],
                ['Balance after', wallet.data ? formatUsd(wallet.data.balanceMinor - draft.amountMinor) : '—'],
              ]}
            />
          </div>
          {!transfer.isError && wallet.data && draft.amountMinor > wallet.data.balanceMinor && (
            <div className="mt-4">
              <Alert tone="warning">This is more than your balance of {formatUsd(wallet.data.balanceMinor)}: the transfer will be declined.</Alert>
            </div>
          )}

          {transfer.isError && (
            <div className="mt-4">
              {canRetry ? (
                <Alert tone="warning" title="We could not confirm the transfer">
                  <p>{errorMessage(err)}</p>
                  <p className="mt-1">Retrying is safe: the same request is sent again and the money moves at most once.</p>
                </Alert>
              ) : (
                <Alert title={transferErrorTitle(err)}>
                  <p>{errorMessage(err)}</p>
                  {slugOf(err) === 'insufficient-funds' && wallet.data && (
                    <p className="mt-1">
                      Your balance is {formatUsd(wallet.data.balanceMinor)}.{' '}
                      <a className="font-semibold underline" href={topUpUrl}>
                        Top up at bank
                      </a>
                    </p>
                  )}
                </Alert>
              )}
            </div>
          )}

          <div className="mt-6 flex flex-wrap justify-end gap-3">
            <Button variant="secondary" onClick={backToEdit} disabled={transfer.isPending}>
              {transfer.isError && !canRetry ? 'Edit transfer' : 'Back'}
            </Button>
            {(!transfer.isError || canRetry) && (
              <Button onClick={confirm} loading={transfer.isPending}>
                {transfer.isPending ? 'Sending…' : canRetry ? 'Retry' : `Confirm and send ${formatUsd(draft.amountMinor)}`}
              </Button>
            )}
          </div>
        </Card>
      </div>
    )
  }

  // ---- Form ----
  const emailNorm = email.trim().toLowerCase()
  const lookupMatches = lookupEmail === emailNorm
  let recipientHint: ReactNode = 'We will show the name of the wallet owner.'
  if (EMAIL_RE.test(emailNorm) && lookupMatches) {
    if (isSelf) recipientHint = <span className="text-amber-700">That's your own email.</span>
    else if (lookup.isFetching) recipientHint = 'Looking up…'
    else if (lookup.data)
      recipientHint = (
        <span className="font-medium text-emerald-700">
          ✓ {lookup.data.displayName} <span className="font-normal text-slate-500">({lookup.data.emailMasked})</span>
        </span>
      )
    else if (statusOf(lookup.error) === 404) recipientHint = <span className="text-rose-600">No wallet user has this email.</span>
    else if (lookup.isError) recipientHint = <span className="text-rose-600">{errorMessage(lookup.error)}</span>
  }

  return (
    <div className="mx-auto max-w-lg">
      <PageHeader
        title="Send money"
        subtitle={wallet.data ? `Available: ${formatUsd(wallet.data.balanceMinor)}` : 'Send USD to another wallet user, free and instant.'}
      />
      <Card>
        <form onSubmit={toReview} className="space-y-5" noValidate>
          <div aria-live="polite">
            <Field
              label="Recipient email"
              type="email"
              autoComplete="off"
              inputMode="email"
              placeholder="bob@demo.local"
              value={email}
              onChange={(e) => setEmail(e.target.value)}
              onBlur={() => setLookupNow(email.trim().toLowerCase())}
              error={errors.recipientEmail}
              hint={recipientHint}
              autoFocus
            />
          </div>
          <div>
            <label htmlFor="amount" className="block text-sm font-medium text-slate-700">
              Amount (USD)
            </label>
            <div className="relative mt-1">
              <span aria-hidden="true" className="pointer-events-none absolute inset-y-0 left-3 flex items-center text-slate-400">
                $
              </span>
              <input
                id="amount"
                inputMode="decimal"
                autoComplete="off"
                placeholder="25.00"
                value={amountText}
                onChange={(e) => setAmountText(e.target.value)}
                aria-invalid={errors.amountMinor ? true : undefined}
                aria-describedby={errors.amountMinor ? 'amount-err' : 'amount-hint'}
                className={`block w-full rounded-lg border-0 py-2 pl-7 pr-3 text-lg tabular-nums shadow-sm ring-1 ring-inset focus:ring-2 focus:ring-inset ${
                  errors.amountMinor ? 'ring-rose-400 focus:ring-rose-500' : 'ring-slate-300 focus:ring-indigo-600'
                }`}
              />
            </div>
            {errors.amountMinor ? (
              <p id="amount-err" className="mt-1 text-xs font-medium text-rose-600">
                {errors.amountMinor}
              </p>
            ) : (
              <p id="amount-hint" className="mt-1 text-xs text-slate-500">
                Up to $10,000.00, at most 2 decimals.
              </p>
            )}
          </div>
          <Field
            label="Memo (optional)"
            maxLength={MEMO_MAX}
            placeholder="Dinner 🍕"
            value={memo}
            onChange={(e) => setMemo(e.target.value)}
            error={errors.memo}
            hint={`${memo.length}/${MEMO_MAX}`}
          />
          <div className="flex justify-end gap-3">
            <ButtonLink to="/" variant="secondary">
              Cancel
            </ButtonLink>
            <Button type="submit" loading={checking}>
              Review
            </Button>
          </div>
        </form>
      </Card>
    </div>
  )
}
