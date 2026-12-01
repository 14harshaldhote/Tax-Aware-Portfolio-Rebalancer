"""Tax-aware rebalancing optimizer.

Decision variables (all as fractions of portfolio value V, which keeps the problem well scaled):
    s_j  dollars sold from tax lot j   / V,   0 <= s_j <= market value of lot j / V
    x_i  dollars bought of security i  / V,   x_i >= 0  (0 if restricted)

New weights:  w = h - A s + x,   where h = current weights and A maps lots to their security.

Objective:
    (w - b)' Sigma (w - b)          tracking error squared: pulls toward the benchmark
  + lambda * sum_j tau_j g_j s_j    tax cost: g_j = (P - basis)/P is the gain per dollar sold,
                                    negative for a loss, so harvesting a loss is a reward
  + kappa  * (sum s + sum x)        turnover penalty: no swarm of tiny trades
  + c      * (sum s + sum x)        trading cost: c = half the bid-ask spread plus fees, per dollar traded

Constraints:
    cash after trades >= cash_target             (sum x <= cash/V + sum s - cash_target)
    sum_j g_j s_j * V <= gain_budget  (optional) net realised gain cap, for transitions
    |sector weight - benchmark sector weight| <= max_sector_active   (optional)

Exclusions (ESG screens, client restrictions): excluded names can't be bought and are dropped from
the benchmark, which is renormalised. Existing holdings are not dumped: the optimizer winds them down
as tax allows, which is how a direct-indexing account adopts a screen without a tax bill.

Whole shares: the QP works in dollars. With whole_shares on, sells and buys are rounded down to whole
shares and the cash left over buys single shares of the names furthest below target, one at a time.
A mixed-integer solve would be exact but slow and needs a commercial solver for this size; the
rounding costs a few basis points of tracking error at most.

TE is quadratic and every other term is linear, so this is a convex QP with a single optimum.
It is solved with cvxpy + Clarabel (both free): SciPy's general SLSQP stalled on this shape.

Wash sales. Selling a lot at a loss and buying the same security (or its share-class twin) in the
same rebalance would make the loss disallowed. A per-security "either harvest or buy" choice is
combinatorial, so we solve twice: a relaxed pass decides, per security, whether it is mainly being
harvested (then buys of it and its twins are forbidden) or bought (then its loss lots are frozen);
the second pass solves with those rules. Securities bought in the last 30 days have their loss lots
frozen from the start, and restricted securities cannot be bought.
"""

from __future__ import annotations

import math
from dataclasses import dataclass, field, replace
from datetime import date, timedelta

import cvxpy as cp
import numpy as np

from app.harvest import Lot, Security, TaxSettings, term


@dataclass
class Problem:
    security_ids: list[int]  # universe order; also the covariance order
    prices: np.ndarray  # N
    benchmark: np.ndarray  # N, sums to 1
    cov: np.ndarray  # N x N, annualised
    lots: list[Lot]
    cash: float
    settings: TaxSettings
    as_of: date
    securities: dict[int, Security]
    restricted_ids: set[int] = field(default_factory=set)  # cannot buy
    recently_bought_ids: set[int] = field(default_factory=set)  # loss lots frozen (wash sale)
    portfolio_version: int | None = None  # the holdings version these lots were read at


@dataclass
class Params:
    lambda_tax: float = 1.0
    kappa: float = 0.0005
    gain_budget: float | None = None
    min_trade: float = 50.0
    spread_bps: float = 0.0  # one-way trading cost per dollar, in basis points
    whole_shares: bool = False
    max_sector_active: float | None = None  # e.g. 0.02: each sector within 2 points of the benchmark
    excluded_ids: frozenset[int] = frozenset()
    cash_target: float = 0.0  # fraction of value to keep in cash after trading


@dataclass
class LotSale:
    lot_id: int
    security_id: int
    ticker: str
    shares: float
    price: float
    cost_basis: float
    realized_gain: float
    term: str


@dataclass
class Buy:
    security_id: int
    ticker: str
    shares: float
    price: float
    amount: float


@dataclass
class Result:
    status: str
    message: str
    tracking_error_before: float
    tracking_error_after: float
    est_tax_cost: float  # signed: negative means the trades lower this year's tax
    realized_short_term: float
    realized_long_term: float
    harvested_losses: float
    turnover: float  # (sells + buys) / V
    cash_after: float
    sells: list[LotSale]
    buys: list[Buy]
    est_trading_cost: float = 0.0  # spread and fees on the proposed trades, dollars


def _floor4(v: float) -> float:
    return math.floor(v * 1e4) / 1e4


def _te(active: np.ndarray, cov: np.ndarray) -> float:
    return float(np.sqrt(max(active @ cov @ active, 0.0)))


class _Model:
    def __init__(self, p: Problem):
        self.p = p
        n, m = len(p.security_ids), len(p.lots)
        self.n, self.m = n, m
        index = {sid: i for i, sid in enumerate(p.security_ids)}
        self.lot_sec = np.array([index[lot.security_id] for lot in p.lots], dtype=int)
        self.lot_mv = np.array([lot.open_qty * p.prices[index[lot.security_id]] for lot in p.lots])
        self.value = float(self.lot_mv.sum() + p.cash)
        self.h = np.bincount(self.lot_sec, weights=self.lot_mv, minlength=n) / self.value
        price_of_lot = p.prices[self.lot_sec]
        basis = np.array([lot.cost_basis for lot in p.lots])
        self.gain_frac = (price_of_lot - basis) / price_of_lot
        self.terms = [term(lot.acquired_on, p.as_of) for lot in p.lots]
        st, lt = p.settings.rate_short_term, p.settings.rate_long_term
        self.tau = np.array([st if t == "ST" else lt for t in self.terms])
        self.tax_per_dollar = self.tau * self.gain_frac
        self.wash_key = [p.securities[sid].wash_key for sid in p.security_ids]
        sectors = sorted({p.securities[sid].sector for sid in p.security_ids})
        self.sector_matrix = np.array(
            [[1.0 if p.securities[sid].sector == sec else 0.0 for sid in p.security_ids] for sec in sectors]
        )
        # Sigma = R R': TE^2 = ||R' a||^2, the form a conic solver expects. Tiny ridge for numerical safety.
        self.cov_root = np.linalg.cholesky(p.cov + 1e-10 * np.eye(n))

    def solve(self, params: Params, no_buy: np.ndarray, frozen_lot: np.ndarray) -> tuple[np.ndarray, str]:
        """Solve the convex QP with cvxpy (Clarabel interior-point solver)."""
        p, m, n = self.p, self.m, self.n
        s = cp.Variable(m, nonneg=True)
        x = cp.Variable(n, nonneg=True)
        lot_matrix = np.zeros((n, m))
        lot_matrix[self.lot_sec, np.arange(m)] = 1.0
        active = self.h - lot_matrix @ s + x - p.benchmark
        objective = (
            cp.sum_squares(self.cov_root.T @ active)
            + params.lambda_tax * (self.tax_per_dollar @ s)
            + (params.kappa + params.spread_bps / 1e4) * (cp.sum(s) + cp.sum(x))
        )
        constraints = [
            s <= np.where(frozen_lot, 0.0, self.lot_mv / self.value),
            x <= np.where(no_buy, 0.0, 1.0),
            p.cash / self.value + cp.sum(s) - cp.sum(x) >= params.cash_target,
        ]
        if params.gain_budget is not None:
            constraints.append(self.gain_frac @ s <= params.gain_budget / self.value)
        if params.max_sector_active is not None:
            sector_active = self.sector_matrix @ active
            constraints += [sector_active <= params.max_sector_active, sector_active >= -params.max_sector_active]
        problem = cp.Problem(cp.Minimize(objective), constraints)
        problem.solve(solver=cp.CLARABEL)
        if problem.status in ("infeasible", "infeasible_inaccurate"):
            raise Infeasible(problem.status)
        if s.value is None or x.value is None:
            raise RuntimeError(f"Optimizer failed: {problem.status}")
        z = np.concatenate([np.clip(s.value, 0, None), np.clip(x.value, 0, None)])
        return z, problem.status


class Infeasible(Exception):
    """The constraints can't all hold (say a sector limit while the lots that would fix it are frozen)."""


def _without_excluded(problem: Problem, excluded: frozenset[int]) -> Problem:
    """Drop excluded names from the benchmark and renormalise: the client's own index."""
    if not excluded:
        return problem
    b = np.where(np.isin(problem.security_ids, list(excluded)), 0.0, problem.benchmark)
    if b.sum() <= 0:
        raise ValueError("Every benchmark name is excluded")
    return replace(problem, benchmark=b / b.sum())


def optimize(problem: Problem, params: Params) -> Result:
    problem = _without_excluded(problem, params.excluded_ids)
    try:
        return _optimize(problem, params)
    except Infeasible:
        if params.max_sector_active is None:
            raise RuntimeError("Optimizer failed: constraints are infeasible") from None
        r = _optimize(problem, replace(params, max_sector_active=None))
        r.message = (
            f"sector limit of {params.max_sector_active:.1%} is not reachable from these holdings "
            f"(frozen wash-sale lots or cash); solved without it. {r.message}"
        )
        r.status = "COMPLETED_WITH_WARNINGS"
        return r


def _optimize(problem: Problem, params: Params) -> Result:
    model = _Model(problem)
    n, m = model.n, model.m
    sids = problem.security_ids

    no_buy = np.array([sid in problem.restricted_ids or sid in params.excluded_ids for sid in sids])
    restricted_keys = {problem.securities[s].wash_key for s in problem.restricted_ids if s in problem.securities}
    no_buy |= np.array([k in restricted_keys for k in model.wash_key])
    is_loss = model.gain_frac < 0
    recent_keys = {problem.securities[s].wash_key for s in problem.recently_bought_ids if s in problem.securities}
    frozen = is_loss & np.array([model.wash_key[model.lot_sec[j]] in recent_keys for j in range(m)])

    # Pass 1: relaxed. Decide per security: harvest it, or buy it.
    z1, _ = model.solve(params, no_buy, frozen)
    loss_sold = np.bincount(model.lot_sec, weights=np.where(is_loss, z1[:m], 0.0), minlength=n)
    relaxed_buys = z1[m:]
    harvested_keys = {model.wash_key[i] for i in range(n) if loss_sold[i] > relaxed_buys[i] and loss_sold[i] > 1e-6}
    no_buy2 = no_buy | np.array([k in harvested_keys for k in model.wash_key])
    frozen2 = frozen | (is_loss & np.array([model.wash_key[model.lot_sec[j]] not in harvested_keys for j in range(m)]))

    # Pass 2: final solve with the wash-sale rules fixed.
    z, solver_status = model.solve(params, no_buy2, frozen2)

    # Drop dust trades; they cost more in attention than they save.
    min_w = params.min_trade / model.value
    z = np.where(z < min_w, 0.0, z)
    s, x = z[:m], z[m:]

    b = problem.benchmark
    te_before = _te(model.h - b, problem.cov)
    w_after = model.h - np.bincount(model.lot_sec, weights=s, minlength=n) + x
    te_after = _te(w_after - b, problem.cov)

    sells: list[LotSale] = []
    st = lt = harvested = 0.0
    for j in np.nonzero(s)[0]:
        lot = problem.lots[j]
        price = float(problem.prices[model.lot_sec[j]])
        shares = min(_floor4(s[j] * model.value / price), lot.open_qty)  # never round up past the lot
        if params.whole_shares and shares < lot.open_qty - 1e-9:
            shares = float(math.floor(shares))  # whole shares, unless the sale empties the lot
        if shares <= 0:
            continue
        gain = round((price - lot.cost_basis) * shares, 2)
        t = model.terms[j]
        st, lt = (st + gain, lt) if t == "ST" else (st, lt + gain)
        harvested += min(gain, 0.0)
        sells.append(
            LotSale(
                lot.lot_id,
                lot.security_id,
                problem.securities[lot.security_id].ticker,
                shares,
                price,
                lot.cost_basis,
                gain,
                t,
            )
        )

    # Buys are paid from cash plus sale proceeds; round shares down and scale so cash never goes negative.
    reserve = params.cash_target * model.value
    available = problem.cash + sum(q.shares * q.price for q in sells) - reserve
    wanted = x * model.value
    scale = min(1.0, max(available, 0.0) / wanted.sum()) if wanted.sum() > 0 else 1.0
    bought: dict[int, float] = {}
    for i in (int(k) for k in np.nonzero(x)[0]):
        price = float(problem.prices[i])
        shares = wanted[i] * scale / price
        shares = float(math.floor(shares)) if params.whole_shares else _floor4(shares)
        if shares > 0:
            bought[i] = shares
    if params.whole_shares:
        _top_up_whole_shares(bought, wanted, problem.prices, available, no_buy2)
    buys = [
        Buy(
            sids[i],
            problem.securities[sids[i]].ticker,
            q,
            float(problem.prices[i]),
            round(q * float(problem.prices[i]), 2),
        )
        for i, q in bought.items()
    ]
    tax = st * problem.settings.rate_short_term + lt * problem.settings.rate_long_term
    cash_after = available + reserve - sum(bu.shares * bu.price for bu in buys)
    traded = sum(q.shares * q.price for q in sells) + sum(bu.amount for bu in buys)
    return Result(
        status="COMPLETED" if solver_status == "optimal" else "COMPLETED_WITH_WARNINGS",
        message=f"solver status: {solver_status}",
        tracking_error_before=round(te_before, 6),
        tracking_error_after=round(te_after, 6),
        est_tax_cost=round(tax, 2),
        realized_short_term=round(st, 2),
        realized_long_term=round(lt, 2),
        harvested_losses=round(harvested, 2),
        turnover=round(float(s.sum() + x.sum()), 6),
        cash_after=round(cash_after, 2),
        sells=sorted(sells, key=lambda q: (q.ticker, q.lot_id)),
        buys=sorted(buys, key=lambda q: q.ticker),
        est_trading_cost=round(traded * params.spread_bps / 1e4, 2),
    )


def _top_up_whole_shares(
    bought: dict[int, float], wanted: np.ndarray, prices: np.ndarray, available: float, no_buy: np.ndarray
) -> None:
    """Spend the cash that rounding down freed: one share at a time of the name furthest below its target."""
    spare = available - sum(q * prices[i] for i, q in bought.items())
    for _ in range(10_000):
        shortfall = {
            i: wanted[i] - bought.get(i, 0.0) * prices[i]
            for i in range(len(wanted))
            if wanted[i] > 0 and not no_buy[i] and prices[i] <= spare
        }
        shortfall = {i: v for i, v in shortfall.items() if v > prices[i] / 2}  # only if it gets closer
        if not shortfall:
            return
        i = max(shortfall, key=lambda k: shortfall[k])
        bought[i] = bought.get(i, 0.0) + 1.0
        spare -= prices[i]


@dataclass
class TransitionYear:
    year: int
    as_of: date
    tracking_error_before: float
    tracking_error_after: float
    realized_gain: float
    est_tax_cost: float
    turnover: float
    trades: int


def transition(problem: Problem, params: Params, years: int) -> list[TransitionYear]:
    """Plan a multi-year move into the index under a yearly net-gain budget.

    Each year: optimise with the budget, apply the trades to a copy of the lots, then step one year.
    Prices and covariance are held flat (a stated simplification: we plan the path, not forecast
    markets). Lots age, so short-term lots become long-term and cheaper to sell.
    """
    plan = []
    current = problem
    for k in range(1, years + 1):
        r = optimize(current, params)
        plan.append(
            TransitionYear(
                k,
                current.as_of,
                r.tracking_error_before,
                r.tracking_error_after,
                round(r.realized_short_term + r.realized_long_term, 2),
                r.est_tax_cost,
                r.turnover,
                len(r.sells) + len(r.buys),
            )
        )
        current = _apply(current, r)
    return plan


def _apply(problem: Problem, result: Result) -> Problem:
    sold: dict[int, float] = {}
    for sale in result.sells:
        sold[sale.lot_id] = sold.get(sale.lot_id, 0.0) + sale.shares
    lots = [replace(lot, open_qty=lot.open_qty - sold.get(lot.lot_id, 0.0)) for lot in problem.lots]
    lots = [lot for lot in lots if lot.open_qty > 1e-9]
    next_id = -1 - len(problem.lots)
    for q in result.buys:
        lots.append(Lot(next_id, q.security_id, problem.as_of, q.shares, q.price))
        next_id -= 1
    return replace(
        problem,
        lots=lots,
        cash=result.cash_after,
        as_of=problem.as_of + timedelta(days=365),
        restricted_ids=set(),
        recently_bought_ids=set(),
    )
