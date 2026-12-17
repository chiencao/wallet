// nexxo-fp: a91bd84c
import { expect, test } from '@playwright/test'
import { ADMIN, DEMO_PASSWORD, apiSignIn, apiSignUp, newApiContext, uniqueUser } from '../support/api'
import { expectOnSignIn, signInViaUi, submitAuthForm } from '../support/ui'
import { balanceCard, newSignedInUser } from '../support/wallet'

// Use cases 1 (sign up, sign in, landing by role) and 2 (logout revokes the access token). docs/design.md §9.

test.describe('UC1 sign up and sign in', () => {
  test('sign up from the sign-in page lands on the dashboard with $0.00', async ({ page }) => {
    const user = uniqueUser('signup')
    await page.goto('/wallet/')
    await expectOnSignIn(page) // anonymous visitor is sent to sign in
    await page.getByRole('link', { name: 'Create an account' }).click()
    await expect(page.getByRole('heading', { name: 'Create your wallet' })).toBeVisible()
    await page.getByLabel('Email').fill(user.email)
    await page.getByLabel('Display name').fill(user.displayName)
    await page.getByLabel('Password').fill(user.password)
    await submitAuthForm(page, 'Create account')

    await expect(page).toHaveURL(/\/wallet\/?$/)
    await expect(page.getByRole('heading', { name: `Hi, ${user.displayName}` })).toBeVisible()
    await expect(balanceCard(page).getByText('$0.00', { exact: true })).toBeVisible()
    await expect(balanceCard(page).getByText(/Virtual account \(for bank top-ups\): \d{4} /)).toBeVisible()
    await expect(page.getByText('No activity yet')).toBeVisible()
  })

  test('a USER signs in and lands on /wallet/', async ({ page, baseURL }) => {
    const user = uniqueUser('signin')
    const api = await newApiContext(baseURL!)
    await apiSignUp(api, user) // created in another context: the browser is still anonymous
    await api.dispose()

    await signInViaUi(page, user.email, user.password)
    await expect(page).toHaveURL(/\/wallet\/?$/)
    await expect(page.getByRole('heading', { name: `Hi, ${user.displayName}` })).toBeVisible()
    await expect(page.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: 'Send' })).toBeVisible()
  })

  test('an ADMIN signs in and lands on /wallet/admin', async ({ page }) => {
    await signInViaUi(page, ADMIN, DEMO_PASSWORD)
    await expect(page).toHaveURL(/\/wallet\/admin$/)
    await expect(page.getByRole('heading', { name: 'Reconciliation', exact: true })).toBeVisible()
    await expect(page.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: 'Investigation' })).toBeVisible()
  })

  test('wrong password shows a generic error; 5 failures lock the account', async ({ page, baseURL }) => {
    const user = uniqueUser('lockout')
    const api = await newApiContext(baseURL!)
    await apiSignUp(api, user)

    await signInViaUi(page, user.email, 'not the right password')
    await expect(page.getByRole('alert')).toHaveText('Email or password is incorrect.')
    await expect(page).toHaveURL(/\/wallet\/signin\?req=/)

    for (let i = 2; i <= 4; i++) {
      const res = await apiSignIn(api, user.email, `wrong password number ${i}`)
      expect(res.status(), `failure ${i}`).toBe(401)
    }
    // The 5th failure locks the account (423), and then even the right password is refused for 15 minutes.
    expect((await apiSignIn(api, user.email, 'wrong password number 5')).status()).toBe(423)
    const locked = await apiSignIn(api, user.email, user.password)
    expect(locked.status()).toBe(423)
    await api.dispose()

    await signInViaUi(page, user.email, user.password)
    await expect(page.getByRole('status')).toBeVisible()
    await expect(page).toHaveURL(/\/wallet\/signin\?req=/)
  })
})

test.describe('UC2 logout revokes', () => {
  test('the access token captured before logout is refused afterwards (401)', async ({ page, baseURL }) => {
    await newSignedInUser(page, 'logout')
    const access = (await page.context().cookies()).find((c) => c.name === 'access_token')
    expect(access, 'access_token cookie').toBeTruthy()
    expect(access!.httpOnly).toBe(true)
    const stolen = await newApiContext(baseURL!, `access_token=${access!.value}`)
    expect((await stolen.get('/api/wallet')).status()).toBe(200)

    await page.getByRole('button', { name: 'Sign out' }).click()
    await expectOnSignIn(page)

    // Same, still unexpired JWT replayed by another client: its jti is on the deny list.
    expect((await stolen.get('/api/wallet')).status()).toBe(401)
    await stolen.dispose()
    // And the browser itself is signed out.
    await page.goto('/wallet/')
    await expectOnSignIn(page)
  })
})
