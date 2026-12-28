// Mirrors the Spring API's JSON (camelCase). Money comes back as numbers.

export interface PortfolioSummary {
  id: number
  name: string
  lotMethod: 'FIFO' | 'HIFO'
  asOf: string
  cash: number
  marketValue: number
  totalValue: number
  costBasis: number
  unrealizedGain: number
  openLots: number
  taxRateShortTerm: number
  taxRateLongTerm: number
  harvestThreshold: number
  /** Masked, e.g. "••••6789"; stored encrypted. */
  accountNumber: string | null
}

export interface Holding {
  securityId: number
  ticker: string
  name: string
  sector: string
  quantity: number
  price: number
  marketValue: number
  weight: number
  benchmarkWeight: number
  activeWeight: number
  costBasis: number
  unrealizedGain: number
  lots: number
}

export interface LotView {
  lotId: number
  securityId: number
  ticker: string
  acquiredOn: string
  daysHeld: number
  term: 'ST' | 'LT'
  quantity: number
  openQty: number
  costBasisPerShare: number
  price: number
  marketValue: number
  unrealizedGain: number
  unrealizedGainPct: number
}

export interface TrackingError {
  portfolioId: number
  asOf: string
  trackingError: number
  portfolioVolatility: number
  benchmarkVolatility: number
  namesHeld: number
  cashWeight: number
}

export interface HarvestLot {
  lotId: number
  acquiredOn: string
  openQty: number
  costBasis: number
  loss: number
  lossPct: number
  term: 'ST' | 'LT'
  taxSaved: number
}

export interface Replacement {
  securityId: number
  ticker: string
  correlation: number
}

export interface Opportunity {
  securityId: number
  ticker: string
  sector: string
  price: number
  lots: HarvestLot[]
  totalLoss: number
  taxSaved: number
  washSaleBlocked: boolean
  washSaleReason: string | null
  replacements: Replacement[]
}

export interface HarvestScan {
  portfolioId: number
  asOf: string
  thresholdPct: number
  opportunities: Opportunity[]
  totalHarvestableLoss: number
  totalTaxSaved: number
}

export interface LotSale {
  lotId: number
  securityId: number
  ticker: string
  shares: number
  price: number
  costBasis: number
  realizedGain: number
  term: 'ST' | 'LT'
}

export interface Buy {
  securityId: number
  ticker: string
  shares: number
  price: number
  amount: number
}

export interface Proposal {
  portfolioId: number
  asOf: string
  lambdaTax: number
  status: string
  trackingErrorBefore: number
  trackingErrorAfter: number
  estTaxCost: number
  realizedShortTerm: number
  realizedLongTerm: number
  harvestedLosses: number
  turnover: number
  cashAfter: number
  sells: LotSale[]
  buys: Buy[]
  /** Half the bid-ask spread plus fees on these trades, dollars. Older runs don't have it. */
  estTradingCost?: number
}

export type RunStatus = 'PENDING' | 'RUNNING' | 'COMPLETED' | 'FAILED' | 'APPROVED' | 'REJECTED'

export interface Run {
  id: number
  portfolioId: number
  kind: 'REBALANCE' | 'HARVEST' | 'TRANSITION'
  status: RunStatus
  lambdaTax: number
  createdAt: string
  completedAt: string | null
  error: string | null
  proposal: Proposal | null
  /** Maker: who asked for it. The checker (decidedBy) must be someone else. */
  createdBy: number | null
  decidedBy: number | null
  decidedAt: string | null
}

export interface AuditEvent {
  id: number
  occurredAt: string
  actorId: number | null
  actorEmail: string | null
  action: string
  entityType: string | null
  entityId: number | null
  portfolioId: number | null
  details: string
}

export interface ApprovalResult {
  runId: number
  status: RunStatus
  sells: number
  buys: number
  tradeIds: number[]
  cashAfter: number
}

export interface FrontierPoint {
  lambdaTax: number
  trackingError: number
  estTaxCost: number
  harvestedLosses: number
  turnover: number
}

export interface Frontier {
  portfolioId: number
  asOf: string
  trackingErrorNow: number
  points: FrontierPoint[]
}

export interface TransitionYear {
  year: number
  asOf: string
  trackingErrorBefore: number
  trackingErrorAfter: number
  realizedGain: number
  estTaxCost: number
  turnover: number
  trades: number
}

export interface TransitionPlan {
  portfolioId: number
  annualGainBudget: number
  assumption: string
  years: TransitionYear[]
}

export interface Restriction {
  securityId: number
  ticker: string
  until: string
  reason: string
}

export interface TradeView {
  id: number
  tradeDate: string
  side: 'BUY' | 'SELL'
  securityId: number
  ticker: string
  quantity: number
  price: number
  reason: string
}

export interface BacktestTaxYear {
  year: number
  realizedShortTerm: number
  realizedLongTerm: number
  tax: number
}

export interface BacktestStrategy {
  name: string
  finalValue: number
  taxesPaid: number
  afterTaxValue: number
  liquidationTax: number
  afterTaxLiquidated: number
  totalReturn: number
  trackingError: number
  turnover: number
  trades: number
  harvestedLosses: number
  years: BacktestTaxYear[]
  tradingCosts: number
  rebalances: number
  delistingGain: number
}

export interface Backtest {
  portfolioId: number
  start: string
  end: string
  years: number
  rebalances: number
  lambdaTax: number
  benchmarkReturn: number
  naive: BacktestStrategy
  taxAware: BacktestStrategy
  pretaxDifference: number
  taxAlpha: number
  taxAlphaLiquidated: number
  assumption: string
  series: { date: string; naive: number; taxAware: number }[]
  reconstitutions: number
  delistings: number
  trigger: BacktestTrigger
}

export type BacktestTrigger = 'calendar' | 'threshold'

export type RiskModel = 'sample' | 'ledoit_wolf' | 'factor'

/** Trading constraints for a proposal; anything left out takes the engine's default. */
export interface TradeOptions {
  spreadBps?: number
  wholeShares?: boolean
  maxSectorActive?: number | null
  cashTarget?: number
  riskModel?: RiskModel
}

export interface Security {
  id: number
  ticker: string
  name: string
  sector: string
  washSaleGroup: string | null
}

export interface Exclusion {
  securityId: number
  ticker: string
  sector: string
  reason: string
}

export interface RebalanceCheck {
  portfolioId: number
  asOf: string
  shouldRebalance: boolean
  reasons: string[]
  trackingError: number
  maxDrift: number
  maxDriftTicker: string | null
  harvestableLoss: number
  cashWeight: number
}

export interface SectorAttribution {
  sector: string
  portfolioWeight: number
  benchmarkWeight: number
  portfolioReturn: number
  benchmarkReturn: number
  allocation: number
  selection: number
  interaction: number
}

export interface Attribution {
  portfolioId: number
  start: string
  end: string
  portfolioReturn: number
  benchmarkReturn: number
  activeReturn: number
  sectors: SectorAttribution[]
  assumption: string
}

export interface DonationLot {
  lotId: number
  securityId: number
  ticker: string
  acquiredOn: string
  shares: number
  marketValue: number
  unrealizedGain: number
  taxAvoided: number
}

export interface CharityPlan {
  portfolioId: number
  asOf: string
  target: number
  donatedValue: number
  taxAvoided: number
  lots: DonationLot[]
  note: string
}

export interface TaxYear {
  year: number
  shortTerm: number
  longTerm: number
  carryInShortTerm: number
  carryInLongTerm: number
  netShortTerm: number
  netLongTerm: number
  ordinaryIncomeOffset: number
  carryForwardShortTerm: number
  carryForwardLongTerm: number
  dividends: number
  washSaleDeferred: number
  washSaleLostInIra: number
  estimatedTax: number
}

export interface TaxSummary {
  householdId: number | null
  household: string | null
  accounts: { id: number; name: string; accountType: 'TAXABLE' | 'IRA' }[]
  rateShortTerm: number
  rateLongTerm: number
  years: TaxYear[]
}

export interface WashSale {
  id: number
  matchedAt: string
  ticker: string
  saleDate: string
  lossPortfolioId: number
  replacementLotId: number
  replacementPortfolioId: number
  replacementBought: string
  shares: number
  disallowedLoss: number
  permanent: boolean
}

export interface CorporateAction {
  id: number
  ticker: string
  kind: 'SPLIT' | 'CASH_DIVIDEND' | 'STOCK_MERGER' | 'SPINOFF'
  exDate: string
  ratio: number | null
  cashPerShare: number | null
  newTicker: string | null
  basisAllocation: number | null
  portfolios: number
}

export interface ClientAccount {
  id: number
  name: string
  accountType: 'TAXABLE' | 'IRA'
  totalValue: number
  unrealizedGain: number
  costBasis: number
  openLots: number
}

export interface Client {
  householdId: number
  name: string
  segment: string | null
  contactName: string | null
  contactEmail: string
  totalValue: number
  unrealizedGain: number
  costBasis: number
  accounts: ClientAccount[]
}

export interface HistoryPoint {
  date: string
  holdings: number
  index: number
}

export interface AdminUser {
  id: number
  email: string
  fullName: string | null
  roles: import('./auth').Role[]
  active: boolean
  lastLoginAt: string | null
  createdAt: string
  portfolios: number
  household: string | null
}

export interface RoleInfo {
  role: import('./auth').Role
  permissions: ('VIEW' | 'TRADE' | 'APPROVE' | 'ADMINISTER')[]
  description: string
  users: number
}

export interface AuditVerification {
  valid: boolean
  checked: number
  firstBrokenId: number | null
}

export interface TaxYtd {
  year: number
  shortTermGains: number
  shortTermLosses: number
  longTermGains: number
  longTermLosses: number
  netShortTerm: number
  netLongTerm: number
  netGains: number
  lossesHarvested: number
  estimatedTaxSaved: number
  harvestingYield: number
  gainBudget: number | null
  budgetUsed: number | null
  closures: number
}

export type AttentionSeverity = 'CRITICAL' | 'WARNING' | 'INFO'
export type AttentionKind = 'APPROVAL' | 'TRACKING_ERROR' | 'HARVEST' | 'GAIN_BUDGET' | 'IDLE_CASH'

export interface AttentionItem {
  severity: AttentionSeverity
  kind: AttentionKind
  portfolioId: number
  account: string
  householdId: number
  household: string
  title: string
  amount: number | null
  ratio: number | null
  link: string
}

export interface Attention {
  items: AttentionItem[]
  accountsChecked: number
  accountsUnavailable: number
}

export interface PreTradeCheck {
  id: 'FOUR_EYES' | 'RESTRICTED' | 'CASH' | 'BUDGET' | 'TRACKING' | 'PRICES'
  label: string
  passed: boolean
  blocking: boolean
  detail: string
}

export interface PreTrade {
  runId: number
  ready: boolean
  checks: PreTradeCheck[]
}

/** One held security's daily closes; `closes[i]` is the close on `dates[i]`, null if it did not trade. */
export interface SecurityPrices {
  securityId: number
  ticker: string
  name: string
  sector: string
  quantity: number
  closes: (number | null)[]
}

export interface PriceHistory {
  portfolioId: number
  dates: string[]
  securities: SecurityPrices[]
  /** The portfolio's index as a level that starts at 100. */
  index: (number | null)[]
}

// Plain-words help (docs/ai.md). "source" says who wrote the text: Claude, or the built-in template.
export type AiSource = 'CLAUDE' | 'TEMPLATE'

export interface Flag {
  kind: 'SWINGS' | 'BIG_MOVE' | 'DRIFT' | 'CONCENTRATION'
  severity: 'INFO' | 'WARN'
  ticker: string | null
  title: string
  detail: string
  numbers: Record<string, number>
}

export interface Flags {
  portfolioId: number
  asOf: string | null
  flags: Flag[]
}

export interface ExplanationNote {
  id: number
  runId: number
  text: string
  source: AiSource
  status: 'DRAFT' | 'APPROVED'
  edited: boolean
  createdBy: number
  createdAt: string
  approvedBy: number | null
  approvedAt: string | null
  heldBackReason: string | null
}

export interface Explanation {
  note: ExplanationNote | null
  canDraft: boolean
  canEdit: boolean
  canApprove: boolean
  claude: boolean
}

export interface TaxLetter {
  year: number
  text: string
  source: AiSource
  model: string | null
  heldBackReason: string | null
  logId: number
}

export interface AskAnswer {
  question: string
  text: string
  source: AiSource
  model: string | null
  heldBackReason: string | null
  toolsUsed: string[]
  logId: number
}

export interface AssistantStatus {
  claude: boolean
  model: string
}
