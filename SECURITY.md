# Security

## Reporting a vulnerability

Contact [the repository owner](https://github.com/N-Tien-L) privately. If you have no private channel, ask for one in a public issue with only a contact request. Keep vulnerability details, reproduction steps and logs out of public issues and pull requests.

Once a private channel is agreed, send the affected tag or commit, deployment mode, impact and minimal steps using synthetic data. Redact personal information and credentials. Revoke any exposed tokens immediately.

## Controls and deployment boundaries

- Accounts support GitHub OAuth2, two-factor sign-in and personal access tokens. Email verification and password recovery use expiring, single-use tokens. Split MCP access also requires account approval.
- Public authentication forms support Turnstile. The local demo uses test keys. Configure real keys before public deployment. Authenticated operations check permissions and apply rate limits.
- GitHub webhook signatures use HMAC-SHA256. Outbound chat webhook URLs are encrypted with AES-GCM. HTTPS URL validation and address checks restrict destinations to mitigate server-side request forgery (SSRF).
- API errors use RFC 7807-style `ProblemDetail` responses. Treat diagnostic output as sensitive.

Keep the demo and Mailpit on loopback. Review [hosted configuration](docs/DEPLOY_SPLIT.md) and [operational limits](docs/SPLIT_STACK_LIMITATIONS.md), including shared internal credentials, backups and data retained after account deletion.
