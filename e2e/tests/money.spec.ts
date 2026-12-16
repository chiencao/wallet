// nexxo-fp: 7753b690
import { expect, test, type Page } from '@playwright/test'
import { randomUUID } from 'node:crypto'
import { BOB, getWallet, post } from '../support/api'
import {
  balanceCard,
  confirmButton,
  expectBalance,
  fillSendForm,
  fund,
  newSignedInUser,
  newUserElsewhere,
  topUpAtBank,
} from '../support/wallet'

// Use cases 3 (bank top-up), 4 (send), 5 (rejected transfers), 6 (safe retry), 9 (activity + ledger detail).

/** Activity list rows (each row links to its detail page) whose text matches. */
const activityRows = (page: Page, text: RegExp) => page.getByRole('main').getByRole('listitem').filter({ hasText: text })

test.describe('UC3 bank top-up', () => {
  test('a top-up at the bank (pre-filled VA) credits the wallet', async ({ page }) => {
    await newSignedInUser(page, 'topup')
    await expect(balanceCard(page).getByText('$0.00', { exact: true })).toBeVisible()

    const reference = await topUpAtBank(page, '50.00')
    await expect(page.getByRole('row', { name: new RegExp(reference) })).toContainText('$50.00') // bank's own list

    await expectBalance(page, 5000)
    await expect(activityRows(page, /Bank top-up/)).toHaveCount(1)
    await expect(activityRows(page, /Bank top-up/)).toContainText('$50.00')
  })
})

test.describe('UC4 send money', () => {
  test('send to another user with recipient lookup; receipt; the recipient sees it', async ({ page, browser }) => {
    const sender = await newSignedInUser(page, 'sender')
    await fund(page, '40.00', 4000)
    const recipient = await newUserElsewhere(browser, 'recipient')

    await fillSendForm(page, recipient.user.email, '12.34', 'e2e lunch', recipient.user.displayName)
    await expect(page.getByRole('heading', { name: 'Review transfer' })).toBeVisible()
    await expect(page.getByText(recipient.user.displayName)).toBeVisible()
    await confirmButton(page).click()

    await expect(page.getByRole('heading', { name: 'Money sent' })).toBeVisible()
    await expect(page.getByText(`to ${recipient.user.displayName}`)).toBeVisible()
    await expect(page.getByText('$27.66')).toBeVisible() // new balance on the receipt
    await expectBalance(page, 2766)

    await expectBalance(recipient.page, 1234)
    const incoming = activityRows(recipient.page, new RegExp(`From ${sender.displayName}`))
    await expect(incoming).toContainText('$12.34')
    await expect(incoming).toContainText('e2e lunch')
    await recipient.context.close()
  })
})

test.describe('UC5 rejected transfers', () => {
  test('insufficient funds is declined and nothing moves', async ({ page }) => {
    await newSignedInUser(page, 'broke') // balance $0.00
    await fillSendForm(page, BOB, '1.00')
    await expect(page.getByText(/more than your balance of \$0\.00/)).toBeVisible()
    await confirmButton(page).click()
    await expect(page.getByRole('alert')).toContainText('Not enough money in your wallet')
    expect((await getWallet(page.request)).balanceMinor).toBe(0)
  })

  test('sending to yourself is refused (form and API)', async ({ page }) => {
    const me = await newSignedInUser(page, 'self')
    await fillSendForm(page, me.email, '1.00')
    await expect(page.getByText("You can't send money to yourself")).toBeVisible()
    await expect(page.getByRole('heading', { name: 'Review transfer' })).toHaveCount(0)

    // The API refuses it too (the form check is only UX).
    const res = await post(page.request, '/api/transfers', { recipientEmail: me.email, amountMinor: 100 }, { 'Idempotency-Key': randomUUID() })
    expect(res.status()).toBe(422)
    expect((await res.json()).type).toMatch(/self-transfer$/)
  })

  test('an unknown recipient is reported by the lookup', async ({ page }) => {
    await newSignedInUser(page, 'unknown')
    await fillSendForm(page, `nobody-${Date.now()}@e2e.local`, '1.00')
    await expect(page.getByText('No wallet user has this email').first()).toBeVisible()
    await expect(page.getByRole('heading', { name: 'Review transfer' })).toHaveCount(0)
  })
})

test.describe('UC6 safe retry', () => {
  test('double-clicking Confirm moves the money once', async ({ page, browser }) => {
    await newSignedInUser(page, 'dblclick')
    await fund(page, '30.00', 3000)
    const recipient = await newUserElsewhere(browser, 'dbl-recipient')

    await fillSendForm(page, recipient.user.email, '10.00', 'double click', recipient.user.displayName)
    await confirmButton(page).dblclick()
    await expect(page.getByRole('heading', { name: 'Money sent' })).toBeVisible()

    await page.getByRole('link', { name: 'Activity' }).click()
    await expect(page.getByRole('heading', { name: 'Activity' })).toBeVisible()
    await expect(activityRows(page, new RegExp(`To ${recipient.user.displayName}`))).toHaveCount(1)
    expect((await getWallet(page.request)).balanceMinor).toBe(2000)
    expect((await getWallet(recipient.page.request)).balanceMinor).toBe(1000)
    await recipient.context.close()
  })

  test('the same Idempotency-Key sent twice returns the first transfer (API)', async ({ page }) => {
    await newSignedInUser(page, 'idem')
    await fund(page, '20.00', 2000)
    const key = randomUUID()
    const body = { recipientEmail: BOB, amountMinor: 500, memo: 'retry' }
    const first = await post(page.request, '/api/transfers', body, { 'Idempotency-Key': key })
    expect(first.status()).toBe(201)
    const again = await post(page.request, '/api/transfers', body, { 'Idempotency-Key': key })
    expect(again.status()).toBe(200)
    expect((await again.json()).id).toBe((await first.json()).id)
    expect((await getWallet(page.request)).balanceMinor).toBe(1500)

    const changed = await post(page.request, '/api/transfers', { ...body, amountMinor: 600 }, { 'Idempotency-Key': key })
    expect(changed.status()).toBe(422) // same key, other body
    expect((await getWallet(page.request)).balanceMinor).toBe(1500)
  })
})

test.describe('UC9 activity and transaction detail', () => {
  test('a transaction detail shows ledger entries that sum to $0.00', async ({ page, browser }) => {
    await newSignedInUser(page, 'ledger')
    await fund(page, '25.00', 2500)
    const recipient = await newUserElsewhere(browser, 'ledger-recipient')
    await fillSendForm(page, recipient.user.email, '7.50', 'ledger check', recipient.user.displayName)
    await confirmButton(page).click()
    await expect(page.getByRole('heading', { name: 'Money sent' })).toBeVisible()
    await recipient.context.close()

    await page.getByRole('link', { name: 'Activity' }).click()
    await expect(activityRows(page, /./)).toHaveCount(2) // the top-up and the transfer, newest first
    await activityRows(page, new RegExp(`To ${recipient.user.displayName}`)).click()

    await expect(page.getByRole('heading', { name: `To ${recipient.user.displayName}` })).toBeVisible()
    await expect(page.getByText('ledger check')).toBeVisible()
    const ledger = page.getByRole('table')
    await expect(ledger.locator('tbody tr')).toHaveCount(2)
    await expect(ledger.locator('tbody')).toContainText('-$7.50')
    await expect(ledger.locator('tbody')).toContainText('+$7.50')
    await expect(ledger.locator('tfoot')).toContainText('$0.00')
    await expect(page.getByText('✓ Entries sum to $0.00 (balanced).')).toBeVisible()

    await page.getByRole('link', { name: '← Back to activity' }).click()
    await activityRows(page, /Bank top-up/).click()
    await expect(page.getByRole('table').locator('tbody tr')).toHaveCount(2)
    await expect(page.getByText('✓ Entries sum to $0.00 (balanced).')).toBeVisible()
  })
})
