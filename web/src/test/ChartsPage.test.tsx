import { render, screen } from '@testing-library/react'
import { MemoryRouter, Route, Routes } from 'react-router-dom'
import { describe, expect, it, vi } from 'vitest'
import ChartsPage from '../pages/ChartsPage'
import { api } from '../api/client'

vi.mock('plotly.js-dist-min', () => ({ default: { react: vi.fn(), purge: vi.fn() } }))

function history(days: number) {
  const dates = Array.from({ length: days }, (_, i) => new Date(Date.UTC(2024, 0, 1 + i)).toISOString().slice(0, 10))
  const walk = (seed: number) => dates.map((_, i) => 100 * (1 + 0.1 * Math.sin(i / (7 + seed)) + i / 2000))
  return {
    portfolioId: 1,
    dates,
    index: walk(0),
    securities: ['AAA', 'BBB', 'CCC', 'DDD'].map((t, k) => ({
      securityId: k + 1, ticker: t, name: `${t} Inc`, sector: k % 2 ? 'Tech' : 'Energy', quantity: 10 + k, closes: walk(k + 1),
    })),
  }
}

describe('ChartsPage', () => {
  it('shows the risk tiles and every chart with an accessible name', async () => {
    vi.spyOn(api, 'prices').mockResolvedValue(history(400))
    render(
      <MemoryRouter initialEntries={['/p/1/charts']}>
        <Routes><Route path="/p/:pid/charts" element={<ChartsPage />} /></Routes>
      </MemoryRouter>,
    )
    expect(await screen.findByRole('heading', { name: 'Charts' })).toBeInTheDocument()
    expect(screen.getByText('Sharpe ratio')).toBeInTheDocument()
    expect(screen.getByText('Worst fall')).toBeInTheDocument()
    const charts = screen.getAllByRole('img')
    expect(charts.length).toBe(17)
    expect(screen.getByRole('img', { name: /3D surface of rolling volatility/ })).toBeInTheDocument()
  })

  it('says so when there is too little history', async () => {
    vi.spyOn(api, 'prices').mockResolvedValue(history(20))
    render(
      <MemoryRouter initialEntries={['/p/1/charts']}>
        <Routes><Route path="/p/:pid/charts" element={<ChartsPage />} /></Routes>
      </MemoryRouter>,
    )
    expect(await screen.findByText(/Not enough price history/)).toBeInTheDocument()
  })
})
