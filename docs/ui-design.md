# UI design: glass frame, dark chart wells

The dashboard uses smoked glass on its frame and a darker, near-solid well under every chart and table.
We chose this design after simulating five versions on the real app with real prices.

## What we tested

We tested each design at the worst point of its background: the brightest spot of the coloured light behind the glass, after blur. At that spot we measured WCAG contrast for primary, secondary and muted text, and for every chart colour. We also ran the chart palette through a colour-blindness validator.

| Design | Glass | Muted text | Weakest chart colour | Gates passed |
|---|---|---|---|---|
| A Frosted white glass | white 10%, blur 24 px | 1.64:1 | 1.37:1 | 0 of 5 |
| B Smoked glass | navy 72%, blur 20 px | 5.44:1 | 4.56:1 | 5 of 5 |
| C Very clear glass | white 4%, blur 40 px | 2.36:1 | 1.98:1 | 0 of 5 |
| **D Glass frame + dark well** | navy 62%, blur 16 px, well 80% | **5.95:1** | **4.99:1** | **5 of 5** |
| E Solid dark (before) | none | 6.12:1 | 5.13:1 | 5 of 5 |

The popular light "glassmorphism" look (A, C) fails for financial numbers. D keeps the glass and passes every gate. Its contrast also varies least across the background, and its blur is the cheapest of the glass designs.

## Rules

- Glass (`.glass`, `.card`) goes on the sidebar, the header, cards and floating layers only. Plots and tables sit in a `.well`.
- Blur stays at 16 px. Heavier blur costs frame time and adds nothing over a dark well.
- People who set "reduce transparency" get solid surfaces. People who set "reduce motion" get no transitions.
- Colour never carries meaning alone. Gains and losses also have an arrow or a shape: up candles are hollow, down candles are solid.
- Up is blue and down is red on the diverging scales, which read apart for all common kinds of colour blindness. Sequential scales use one hue, dark to light.
- No chart has two y-axes. Each 3D chart has flat charts on the page that show the same numbers, because depth makes values hard to read exactly.

## Charts page

`/p/:id/charts` works everything out in the browser from one call to `GET /api/v1/portfolios/{id}/prices`. The maths is in `web/src/quant/quant.ts`, with unit tests.

- Risk tiles: annual return, volatility, Sharpe, worst fall, beta and R², 1-day VaR and expected shortfall at 95%, skew and kurtosis.
- Flat charts: growth of 100 (linear or log), drawdown, weekly candles with Bollinger bands, return histogram with a bell curve, rolling volatility, rolling beta, monthly return heatmap, correlation heatmap, risk and return bubbles, a Monte Carlo fan from 2,000 bootstrap paths, a sector treemap, a sector waterfall, sector violins and a sector wheel.
- 3D charts: random portfolios by volatility, return and concentration; holdings by volatility, beta and return; and a rolling volatility surface.

Plotly loads only when the page opens, so the rest of the app stays light.
