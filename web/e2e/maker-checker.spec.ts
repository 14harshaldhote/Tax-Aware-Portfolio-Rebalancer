import { expect, test } from '@playwright/test'
import { expectAccessible, signIn, signOut } from './helpers'

/**
 * The core flow through every service: an advisor asks for a proposal, the API queues it, a
 * quant worker solves it from the Redis stream, and a different person (the approver) signs it
 * off before any trade is booked. The advisor is not allowed to approve their own proposal.
 */
test('an advisor proposes, the worker solves it, and only a second person can approve it', async ({ page }) => {
  await signIn(page, 'Advisor')
  await expect(page.getByRole('heading', { name: 'Holdings' })).toBeVisible()

  await page.getByRole('link', { name: 'Optimize' }).click()
  await page.getByRole('button', { name: 'Run optimizer' }).click()
  await expect(page).toHaveURL(/\/p\/\d+\/runs\/\d+$/)
  const proposalUrl = new URL(page.url()).pathname

  // Solved asynchronously by the worker; the page polls until the run completes.
  await expect(page.getByText('COMPLETED', { exact: true })).toBeVisible({ timeout: 60_000 })
  await expect(page.getByText(/four-eyes rule/)).toBeVisible()
  await expect(page.getByRole('button', { name: 'Approve and trade' })).toHaveCount(0)
  // The pre-trade checklist blocks the maker and says why.
  await expect(page.getByRole('heading', { name: 'Pre-trade checks' })).toBeVisible()
  await expect(page.getByText('Blocked', { exact: true })).toBeVisible()
  await expect(page.getByText('A second person approves: failed, blocks approval')).toBeAttached()
  await expectAccessible(page, 'Proposal (maker)')

  await signOut(page)
  await signIn(page, 'Approver')
  await page.goto(proposalUrl)
  await expect(page.getByText('A second person approves: passed')).toBeAttached()
  await expect(page.getByText(/^Ready/)).toBeVisible()
  await page.getByRole('button', { name: 'Approve and trade' }).click()
  await expect(page.getByText('APPROVED', { exact: true })).toBeVisible()
})
