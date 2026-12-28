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
two demo portfolios. Then open **https://localhost:3443**.

The app only speaks HTTPS, with a quantum-safe key exchange. On your own computer it uses a
certificate it made itself, so the browser warns once: choose *Advanced* and *Continue*.
http://localhost:3000 sends you to the HTTPS address.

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
| https://localhost:3443 | The dashboard |
| https://localhost:3443/api/v1/signing-keys | The public keys that signed records can be checked with |
| http://localhost:3001 | Grafana monitoring dashboard |

The API, the quant engine, Postgres and Redis aren't published, so nothing can skip HTTPS. To reach
them while developing (Swagger UI, psql, `npm run dev`), add the dev file:

```bash
docker compose -f docker-compose.yml -f docker-compose.dev.yml up --build
```

| Address (dev file only) | What |
| --- | --- |
| http://localhost:8080/swagger-ui.html | API documentation (try the calls in the browser) |
| http://localhost:8000/docs | Quant engine documentation |

## Upgrading from an older copy

The database is now Postgres 18 on a new volume (`pgdata18`), because a Postgres 16 data folder
can't be opened by 18. The first `docker compose up` after pulling starts with an empty database and
loads the demo data again. The old volume is left as it was; remove it with `docker volume rm` once
you don't need it.

## Stop it

```bash
docker compose down        # stop
docker compose down -v     # stop and delete the data, to start fresh next time
```

## Without Docker

Running each service by hand (Java 21, Python 3.11+ and Node 20), and running the tests, are covered in the
[developer guide](developer-guide.md#running-it-in-more-detail).
