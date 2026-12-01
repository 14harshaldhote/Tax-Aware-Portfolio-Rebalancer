# 0006. Roles in our own JWT, not Entra ID

**Status:** accepted

## Context
The project needs role-based access (client, advisor, approver, viewer, admin), per-portfolio
membership and maker-checker. A bank would put this behind its identity provider (Entra ID, Okta),
but that needs a tenant and an account.

## Decision
The API signs its own HS256 access tokens (15 minutes) with a `roles` claim, and issues rotating
refresh tokens (7 days). Reusing a refresh token revokes the whole login. Logout puts the access
token's id on a Redis deny-list until it expires. Portfolio access is checked per request against
`portfolio_member`.

## Consequences
- Runs anywhere with no external account, and the security rules are visible in code and tests.
- Moving to Entra ID means switching Spring's resource server to the tenant's JWKS URL and mapping
  its app roles to the same `Role` enum. Membership checks, maker-checker and audit stay as they are.
- Given up for now: SSO, MFA, and central user lifecycle.
