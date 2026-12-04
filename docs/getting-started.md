# Getting started

## What you need

- [Docker Desktop](https://www.docker.com/products/docker-desktop/) (or Docker Engine with Compose)
- [Git](https://git-scm.com/)
- About 4 GB of free memory for the containers

## Run it

```bash
git clone https://github.com/14harshaldhote/Tax-Aware-Portfolio-Rebalancer.git
cd Tax-Aware-Portfolio-Rebalancer
docker compose up --build
```

The first build takes a few minutes. When it's done, a one-off job loads three years of prices and
two demo portfolios. Then open **http://localhost:3000**.

## Demo users

All demo users have the password `demo1234`. The sign-in page fills each one in with one click.

| User | Role | Can do |
| --- | --- | --- |
| `demo@rebalancer.local` | Client | View, propose and trade their own portfolios |
| `advisor@rebalancer.local` | Advisor | View, propose and trade for clients |
| `approver@rebalancer.local` | Approver | Approve or reject proposals made by someone else |
| `viewer@rebalancer.local` | Viewer | Read only |
| `admin@rebalancer.local` | Admin | Everything, plus user and role administration and the audit-trail check |

Three more clients (`chen@`, `okafor@` and `romero@rebalancer.local`, same password) own the other households in the client book.

**Try the main flow:**
1. Sign in as the advisor.
2. Pick *Legacy concentrated*, open **Optimize** and press **Run optimizer**.
3. Sign out from the profile menu at the top right, sign in as the approver, open the proposal and approve it.

## Other addresses

| Address | What |
| --- | --- |
| http://localhost:3000 | The dashboard |
| http://localhost:8080/swagger-ui.html | API documentation (try the calls in the browser) |
| http://localhost:8000/docs | Quant engine documentation |
| http://localhost:3001 | Grafana monitoring dashboard |

## Stop it

```bash
docker compose down        # stop
docker compose down -v     # stop and delete the data, to start fresh next time
```

## Without Docker

Running each service by hand (Java 21, Python 3.11+ and Node 20), and running the tests, are covered in the
[developer guide](developer-guide.md#running-it-in-more-detail).
