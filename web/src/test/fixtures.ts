export const account = (id: number, name: string, accountType: 'TAXABLE' | 'IRA' = 'TAXABLE') => ({
  id, name, accountType, totalValue: 1_000_000, unrealizedGain: 200_000, costBasis: 800_000, openLots: 40,
})

export const hart = {
  householdId: 1, name: 'Hart Family', segment: 'Private client', contactName: 'Eleanor Hart',
  contactEmail: 'demo@rebalancer.local', totalValue: 2_000_000, unrealizedGain: 400_000, costBasis: 1_600_000,
  accounts: [account(1, 'Core direct index'), account(2, 'Legacy concentrated')],
}

export const chen = {
  householdId: 2, name: 'Chen Holdings', segment: 'Founder', contactName: 'Robert Chen',
  contactEmail: 'chen@rebalancer.local', totalValue: 1_500_000, unrealizedGain: -50_000, costBasis: 1_550_000,
  accounts: [account(5, 'Founder shares'), account(6, 'Rollover IRA', 'IRA')],
}

export const item = (over: Record<string, unknown>) => ({
  severity: 'WARNING', kind: 'HARVEST', portfolioId: 1, account: 'Core direct index', householdId: 1,
  household: 'Hart Family', title: 'Losses ready to harvest', amount: 22_000, ratio: null, link: '/p/1/harvest', ...over,
})

export const attention = {
  accountsChecked: 4, accountsUnavailable: 1,
  items: [
    item({ severity: 'CRITICAL', kind: 'APPROVAL', title: 'Proposal #3 is waiting for approval', amount: -2621, link: '/p/1/runs/3' }),
    item({ severity: 'CRITICAL', kind: 'TRACKING_ERROR', title: 'Drifting from the index', amount: null, ratio: 0.117,
      portfolioId: 5, account: 'Founder shares', householdId: 2, household: 'Chen Holdings', link: '/p/5/optimize' }),
    item({ severity: 'CRITICAL', kind: 'GAIN_BUDGET', title: 'Gains budget exceeded', amount: 295_000, ratio: 1.97,
      portfolioId: 2, account: 'Legacy concentrated', link: '/p/2/overview' }),
    item({}),
    item({ severity: 'INFO', kind: 'IDLE_CASH', title: 'Idle cash', amount: 41_000, ratio: 0.027, portfolioId: 2,
      account: 'Legacy concentrated', link: '/p/2/optimize' }),
  ],
}

export const ytd = (over: Record<string, unknown> = {}) => ({
  year: 2026, shortTermGains: 188, shortTermLosses: -3231, longTermGains: 0, longTermLosses: -1202, netShortTerm: -3043,
  netLongTerm: -1202, netGains: -4245, lossesHarvested: 4433, estimatedTaxSaved: 1436, harvestingYield: 0.0028,
  gainBudget: 25_000, budgetUsed: 0, closures: 29, ...over,
})

export const check = (portfolioId: number, trackingError: number) => ({
  portfolioId, asOf: '2026-11-30', shouldRebalance: true, reasons: ['AAPL is 3.43% off its benchmark weight (limit 1.00%)'],
  trackingError, maxDrift: 0.034, maxDriftTicker: 'AAPL', harvestableLoss: -22_000, cashWeight: 0.015,
})
