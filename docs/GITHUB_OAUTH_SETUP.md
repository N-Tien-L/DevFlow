# GitHub sign-in setup (T-049)

GitHub sign-in is **off by default** (`GITHUB_OAUTH_ENABLED=false`): local runs, CI and tests need no GitHub app, the
"Continue with GitHub" button is hidden and every `/api/v1/auth/oauth/**` endpoint answers 404.

## 1. Register one GitHub OAuth App per environment

GitHub → Settings → Developer settings → **OAuth Apps** → New OAuth App (use an organization account for production).

| Field | Value |
|---|---|
| Homepage URL | `FRONTEND_BASE_URL`, e.g. `https://devflow.example.com` |
| Authorization callback URL | `FRONTEND_BASE_URL` + `/api/v1/auth/oauth/github/callback` |

Examples of the callback URL:
- Vite dev server: `http://localhost:5173/api/v1/auth/oauth/github/callback`
- Docker Compose stack: `http://localhost:3000/api/v1/auth/oauth/github/callback`
- Production: `https://<host>/api/v1/auth/oauth/github/callback`

The API is served on the same origin as the SPA (Vite proxy locally, nginx in production), so the redirect URI is
derived from `FRONTEND_BASE_URL`; there is no separate setting. The callback URL registered on GitHub must match it
exactly. Device flow is not needed. DevFlow requests only the `read:user user:email` scopes.

## 2. Configure the backend

```bash
GITHUB_OAUTH_ENABLED=true
GITHUB_OAUTH_CLIENT_ID=<client id>
GITHUB_OAUTH_CLIENT_SECRET=<client secret>   # secret store only, never commit
GITHUB_OAUTH_SECURE_COOKIE=true              # false only for plain-http hosts other than localhost
```

Enabling the flag without the id or secret makes the application refuse to start.

## 3. Rollback

Set `GITHUB_OAUTH_ENABLED=false`. The button disappears and the endpoints answer 404. Accounts created through GitHub
cannot sign in until it is re-enabled, unless their owner sets a password through "Forgot password", which keeps
working. No schema rollback is needed.
