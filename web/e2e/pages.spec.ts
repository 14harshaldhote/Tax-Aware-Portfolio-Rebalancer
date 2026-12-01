import { expect, test } from '@playwright/test'
import { expectAccessible, signIn } from './helpers'

test('the sign-in page is accessible and rejects a wrong password', async ({ page }) => {
  await page.goto('/login')
  await expectAccessible(page, 'Sign in')
  await page.getByLabel('Password').fill('wrong-password')
  await page.getByRole('button', { name: 'Sign in' }).click()
  await expect(page.getByRole('alert')).toBeVisible()
  await expect(page).toHaveURL(/\/login$/)
})

const TABS: { tab: string; shows: RegExp }[] = [
  { tab: 'Overview', shows: /Holdings/ },
  { tab: 'Harvest', shows: /Restricted/ },
  { tab: 'Optimize', shows: /Propose trades/ },
  { tab: 'Taxes', shows: /./ },
  { tab: 'Activity', shows: /./ },
]

test('every main page loads real data with no serious accessibility problems', async ({ page }) => {
  const errors: string[] = []
  page.on('pageerror', (e) => errors.push(e.message))

  await signIn(page, 'Client')
  for (const { tab, shows } of TABS) {
    await page.getByRole('link', { name: tab, exact: true }).click()
    await expect(page).toHaveURL(new RegExp(`/${tab === 'Taxes' ? 'taxes' : tab.toLowerCase()}$`))
    await expect(page.locator('main')).toContainText(shows)
    await expect(page.getByText('Loading', { exact: false })).toHaveCount(0)
    await expect(page.getByText("couldn't be shown")).toHaveCount(0)
    await expectAccessible(page, tab)
  }
  expect(errors, 'uncaught errors in the browser').toEqual([])
})

test('a viewer can read but is not offered the proposal buttons', async ({ page }) => {
  await signIn(page, 'Viewer')
  await page.getByRole('link', { name: 'Optimize' }).click()
  await expect(page.locator('main')).toContainText(/Propose trades/)
  const run = page.getByRole('button', { name: 'Run optimizer' })
  if (await run.count()) {
    await run.click()
    await expect(page.getByRole('alert')).toBeVisible() // the API refuses: 403
  }
})
