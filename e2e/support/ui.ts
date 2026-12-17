// nexxo-fp: cc63796f
import { expect, type Page } from '@playwright/test'

const RATE_LIMITED = /Too many attempts from your network/

/**
 * Clicks a sign-in / sign-up submit button; if the app answers 429 (10 attempts per minute per IP, shared by the
 * whole suite) the page shows "Too many attempts…": wait and submit again.
 */
export async function submitAuthForm(page: Page, buttonName: string): Promise<void> {
  for (let attempt = 0; attempt < 15; attempt++) {
    await page.getByRole('button', { name: buttonName }).click()
    const limited = page.getByText(RATE_LIMITED)
    const outcome = await Promise.race([
      page.waitForURL((u) => !/\/wallet\/(signin|signup)$/.test(u.pathname), { timeout: 15_000 }).then(() => 'left' as const),
      limited.waitFor({ timeout: 15_000 }).then(() => 'limited' as const),
      page.locator('[role=alert], [role=status]').first().waitFor({ timeout: 15_000 }).then(() => 'alert' as const),
    ]).catch(() => 'timeout' as const)
    if (outcome !== 'limited' && !(await limited.isVisible())) return
    await page.waitForTimeout(7_000)
  }
  throw new Error('still rate limited after 15 attempts')
}

export async function signInViaUi(page: Page, email: string, password: string): Promise<void> {
  await page.goto('/wallet/signin') // starts a sign-in: /auth/login → /oauth2/authorize → back with ?req=
  await expect(page).toHaveURL(/\/wallet\/signin\?req=/)
  await page.getByLabel('Email').fill(email)
  await page.getByLabel('Password').fill(password)
  await submitAuthForm(page, 'Sign in')
}

export async function expectOnSignIn(page: Page): Promise<void> {
  await expect(page).toHaveURL(/\/wallet\/signin\?req=/)
  await expect(page.getByRole('heading', { name: 'Sign in to Wallet' })).toBeVisible()
}
