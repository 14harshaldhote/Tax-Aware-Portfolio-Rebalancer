import { screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import ClientsPage from '../pages/ClientsPage'
import { attention, chen, hart } from './fixtures'
import { mockApi, renderAt } from './helpers'

afterEach(() => vi.unstubAllGlobals())

it('ranks what needs attention across the book and lists every household', async () => {
  mockApi({ '/attention': attention, '/clients': [hart, chen] })
  renderAt('/clients', '/clients', <ClientsPage />)

  expect(await screen.findByText('Proposal #3 is waiting for approval')).toBeInTheDocument()
  expect(screen.getByText('3 critical')).toBeInTheDocument()
  expect(screen.getByText('1 warning')).toBeInTheDocument()
  expect(screen.getByText('est. tax -$2,621')).toBeInTheDocument()
  expect(screen.getByText('11.70% tracking error')).toBeInTheDocument()
  expect(screen.getByText('197% of budget used')).toBeInTheDocument()
  expect(screen.getByRole('link', { name: /Review Core direct index/ })).toHaveAttribute('href', '/p/1/runs/3')
  expect(screen.getByText('Market checks unavailable for 1 accounts')).toBeInTheDocument()

  expect(screen.getByRole('link', { name: 'Hart Family' })).toHaveAttribute('href', '/clients/1')
  expect(screen.getByText('Assets under management')).toBeInTheDocument()

  await userEvent.click(screen.getByRole('button', { name: /accounts of Chen Holdings/ }))
  expect(screen.getByRole('button', { name: /Rollover IRA/ })).toBeInTheDocument()

  await userEvent.type(screen.getByRole('textbox', { name: 'Search clients' }), 'zzz')
  expect(screen.getByText('No client matches “zzz”')).toBeInTheDocument()
})

it('shows all clear when nothing needs a person, and folds a long list', async () => {
  mockApi({ '/attention': { accountsChecked: 2, accountsUnavailable: 0, items: [] }, '/clients': [hart] })
  renderAt('/clients', '/clients', <ClientsPage />)
  expect(await screen.findByText('All clear: nothing needs a decision.')).toBeInTheDocument()
})

it('offers to show every item when there are more than fit', async () => {
  const many = { ...attention, items: [...attention.items, ...attention.items] }
  mockApi({ '/attention': many, '/clients': [hart] })
  renderAt('/clients', '/clients', <ClientsPage />)
  const more = await screen.findByRole('button', { name: 'Show all 10' })
  const list = screen.getAllByRole('list')[0]
  expect(within(list).getAllByRole('listitem')).toHaveLength(7)
  await userEvent.click(more)
  expect(within(list).getAllByRole('listitem')).toHaveLength(10)
})
