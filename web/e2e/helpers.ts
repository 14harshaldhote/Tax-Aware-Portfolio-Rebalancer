import AxeBuilder from '@axe-core/playwright'
import { expect, type Page } from '@playwright/test'

export async function signIn(page: Page, role: 'Client' | 'Advisor' | 'Approver' | 'Viewer' | 'Admin') {
  await page.goto('/login')
  await page.getByRole('button', { name: role, exact: true }).click()
  await page.getByRole('button', { name: 'Sign in' }).click()
  await expect(page).toHaveURL(/\/p\/\d+\/overview$/)
}

export async function signOut(page: Page) {
  await page.locator('header button[aria-haspopup="menu"]').click()
  await page.getByRole('menuitem', { name: 'Sign out' }).click()
  await expect(page).toHaveURL(/\/login$/)
}

/**
 * WCAG 2.1 A and AA checks with axe. Serious and critical problems fail the test; minor ones
 * are printed so they can be fixed without blocking a release.
 */
export async function expectAccessible(page: Page, what: string) {
  const results = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa']).analyze()
  const blocking = results.violations.filter((v) => v.impact === 'serious' || v.impact === 'critical')
  for (const v of results.violations.filter((x) => !blocking.includes(x))) {
    console.log(`[a11y] ${what}: ${v.impact} ${v.id} (${v.nodes.length}) ${v.help}`)
  }
  expect(
    blocking.map((v) => `${v.id}: ${v.help} — ${v.nodes.map((n) => n.target.join(' ')).slice(0, 3).join(', ')}`),
    `${what} has serious accessibility problems`,
  ).toEqual([])
}
