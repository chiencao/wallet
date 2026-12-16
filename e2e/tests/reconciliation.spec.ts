// nexxo-fp: 224fc4cf
import { expect, test, type Page } from '@playwright/test'
import { ADMIN, DEMO_PASSWORD } from '../support/api'
import { waitForEmail } from '../support/mailpit'
import { balanceCard, expectBalance, newSignedInUser, openAs, topUpAtBank } from '../support/wallet'

// Use cases 11 (lost webhook → reconciliation finds MISSING_IN_WALLET → alert email) and 12 (admin posts the missing
// deposit with a note → the user is credited → a re-run no longer reports it). Runs for today (UTC): a MANUAL run
// supersedes an older run of the same day, so this test can be repeated on a persistent database.

const todayUtc = () => new Date().toISOString().slice(0, 10)

/** Admin dashboard → "Run now" for `date` → opens the run and waits until it has finished. Returns the run id. */
async function runReconciliation(admin: Page, date: string): Promise<string> {
  await admin.goto('/wallet/admin')
  await expect(admin.getByRole('heading', { name: 'Reconciliation', exact: true })).toBeVisible()
  const runNow = admin.getByRole('button', { name: 'Run now' })
  await expect(runNow).toBeEnabled({ timeout: 60_000 }) // disabled while another run is in progress
  await admin.getByLabel('Business date (UTC)').fill(date)
  await runNow.click()
  await expect(admin.getByText(`Reconciliation started for ${date}.`)).toBeVisible()
  await admin.getByRole('link', { name: 'Open the run' }).click()
  await expect(admin).toHaveURL(/\/wallet\/admin\/reconciliation\/runs\/[^/]+$/)
  await expect(admin.getByRole('heading', { name: `Run for ${date}` })).toBeVisible()
  await expect(admin.getByText('Running…')).toHaveCount(0, { timeout: 60_000 })
  return admin.url().split('/').pop()!
}

const itemRow = (admin: Page, reference: string) => admin.getByRole('row').filter({ hasText: reference })

test.describe('UC11 + UC12 reconciliation', () => {
  test('a lost bank webhook is found, alerted by email, repaired by the admin, and the re-run is clean', async ({ page, browser }) => {
    const date = todayUtc()
    await newSignedInUser(page, 'recon')
    const admin = await openAs(browser, ADMIN, DEMO_PASSWORD)

    let reference = ''
    await test.step('bank top-up with "Don\'t send webhook": the wallet is not credited', async () => {
      reference = await topUpAtBank(page, '33.21', "Don't send webhook")
      await expect(page.getByRole('row', { name: new RegExp(reference) })).toContainText('DROP')
      await page.waitForTimeout(3_000) // give a (wrongly) sent webhook time to arrive
      await page.goto('/wallet/')
      await expect(balanceCard(page).getByText('$0.00', { exact: true })).toBeVisible()
    })

    let runId = ''
    await test.step('UC11 admin "Run now" for today reports MISSING_IN_WALLET', async () => {
      runId = await runReconciliation(admin.page, date)
      await expect(admin.page.getByText('ISSUES', { exact: true }).first()).toBeVisible()
      const row = itemRow(admin.page, reference)
      await expect(row).toHaveCount(1)
      await expect(row).toContainText('Missing in wallet')
      await expect(row).toContainText('$33.21')
      await expect(row).toContainText('OPEN')
    })

    await test.step('UC11 an alert email for the run is in Mailpit', async () => {
      const mail = await waitForEmail(`[Wallet] Reconciliation ${date}`, runId)
      expect(mail.subject).toMatch(/issue\(s\)$/)
      expect(mail.text).toContain('MISSING_IN_WALLET')
      expect(mail.text).toContain(`/wallet/admin/reconciliation/runs/${runId}`)
    })

    await test.step('UC12 admin posts the missing deposit (a note is required)', async () => {
      await itemRow(admin.page, reference).getByRole('button', { name: 'Post missing deposit' }).click()
      const dialog = admin.page.getByRole('dialog', { name: 'Post missing deposit' })
      await expect(dialog).toBeVisible()
      await expect(dialog).toContainText(reference)
      const submit = dialog.getByRole('button', { name: 'Post missing deposit' })
      await expect(submit).toBeDisabled() // no note yet
      await dialog.getByLabel(/^Note/).fill(`E2E: webhook for ${reference} was dropped; amount confirmed on the bank statement.`)
      await submit.click()
      await expect(dialog).toBeHidden()
      const row = itemRow(admin.page, reference)
      await expect(row).toContainText('RESOLVED')
      await expect(row).toContainText('E2E: webhook')
    })

    await test.step('UC12 the user is credited', async () => {
      await expectBalance(page, 3321)
      await expect(page.getByRole('main').getByRole('listitem').filter({ hasText: /Bank top-up/ })).toContainText('$33.21')
    })

    await test.step('UC12 a re-run no longer reports the reference', async () => {
      const rerunId = await runReconciliation(admin.page, date)
      expect(rerunId).not.toBe(runId)
      await expect(itemRow(admin.page, reference)).toHaveCount(0)
      // CLEAN unless an older test run on this database left an unrelated, unresolved issue for today.
      const clean = await admin.page.getByText('No issues found').isVisible()
      const note = clean ? 'CLEAN' : 'other open issues for today (not from this test)'
      test.info().annotations.push({ type: 're-run', description: note })
      console.log(`reconciliation re-run for ${date}: ${note}`)
      if (!clean) await expect(admin.page.getByRole('row').filter({ hasText: 'Missing in wallet' }).filter({ hasText: reference })).toHaveCount(0)
    })
    await admin.context.close()
  })
})
