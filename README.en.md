# Report Studio

[![CI](https://github.com/wfukatsu/report-studio/actions/workflows/ci.yml/badge.svg)](https://github.com/wfukatsu/report-studio/actions/workflows/ci.yml)

🌐 **日本語**: see [README.md](./README.md).

A web application for designing business reports and forms by drag-and-drop, with
PDF/PNG export and ScalarDB integration. It natively supports the elements Japanese
business documents need (quotations, invoices, tax forms): _hanko_ seal boxes,
Japanese era (_wareki_) dates, vertical text, and _furigana_ ruby annotations.

![Designer — editing a quotation template](docs/images/designer.png)

The designer's `{{fieldKey}}` tokens (left) resolve to real data in the live preview (right):

![Live preview — data binding resolution](docs/images/live-preview.png)

### Workflow at a glance

Log in → pick a template → edit → preview → bind → export → responses/status — captured from an actual session. See the [user manual](docs/user-manual.md) for a step-by-step guide.

![Report Studio walkthrough](docs/images/manual/walkthrough.gif)

## Features

- **Visual design** — drag-and-drop report layout
- **24 element types** — text, data fields, charts, barcodes, and Japan-specific
  elements (hanko seals, revenue stamps, approval rows, era selectors)
- **Data binding** — dynamic values via `{{fieldKey}}` tokens
- **ScalarDB integration** — read table schemas and bind data
- **PDF/PNG export** — both client-side and server-side; the canvas and the server PDF render with the same self-hosted Noto fonts, so preview and output match
- **Tenant information** — embed org info (company name, logo, address) into reports
- **Version control** — template version history, automatic pre-edit snapshots (capped by `MAX_TEMPLATE_VERSIONS`), and restore
- **Form response collection** — collect responses from public forms, export to Excel/PDF
- **Calculation & validation** — JEXL-based calculation rules and input validation
- **Keycloak (OIDC) login** — Keycloak (OpenID Connect) login can be used alongside the built-in authentication (`AUTH_MODE`)
- **Built-in AI chat editor (BYOK)** — edit reports in plain language from the designer's right-sidebar **AI** tab with OpenAI, Anthropic, Google Gemini, or OpenAI-compatible gateways (Ollama, vLLM, LiteLLM), server-validated diff previews, and one-click Undo
- **AI agent integration (MCP / CLI / Scoped PAT)** — dual-transport MCP server (local `stdio` and shared stateless Streamable HTTP with 9 tiered tools & 4 resources), atomic `PATCH /ops`, live visual `render-preview` API, scoped PAT presets, and actor audit trail ([AI Integration Guide](docs/ai-integration.md))

## Tech Stack

| Layer | Technology |
|-------|------------|
| Frontend | Vite 8 + React 19 + TypeScript 7 (native tsc; a TS6 API alias coexists for typescript-eslint) |
| State | Zustand 5 (Immer middleware) |
| Styling | Tailwind CSS 4 + Radix UI |
| Drag & drop | @dnd-kit/core |
| Backend | Java 21 + Javalin 7 |
| Database | ScalarDB 3.20 + SQLite (development) |
| Testing | Vitest 5 + Playwright (frontend) / JUnit 5 (backend) |
| Component catalog | Storybook 11 |
| AI / MCP | `@modelcontextprotocol/sdk` (`stdio` / Streamable HTTP) + Java 21 `HttpClient` (BYOK LLM proxy) |

## Quick Start with Docker (recommended)

Run the full stack (frontend + backend + SQLite) with a single command — no local
Node.js or JDK required. Requires [Docker](https://docs.docker.com/get-docker/) and
Docker Compose.

```bash
git clone https://github.com/wfukatsu/report-studio.git
cd report-studio

docker compose up --build
```

Then open **http://localhost:8080** and log in as `admin` / `changeme`.

- **Data persistence**: the SQLite database is stored in the named volume
  `report-studio-data` and survives container recreation. Stop with `docker compose down`
  (keeps data); add `-v` to also delete the data.
- **Change the port**: if 8080 is taken, use `APP_PORT=8090 docker compose up --build`
  (`ALLOWED_ORIGIN` follows automatically).
- **Initial password**: for anything public, set it before the first start with
  `ADMIN_PASSWORD=... docker compose up --build`.

> nginx serves the static assets and reverse-proxies `/api` to the backend as the same
> origin, so the browser sees a single origin (no CORS needed; cookies and CSRF checks
> just work). See [`docker-compose.yml`](./docker-compose.yml) and
> [`docker/nginx.conf`](./docker/nginx.conf).

## Quick Start from Source (~15 min)

### Prerequisites

- Node.js 22+ / npm 10+ (CI runs on Node 22)
- JDK 21 ([Temurin](https://adoptium.net/) or `brew install openjdk@21`)

> **Mind the JDK version:** the backend Gradle build requires a Java 21 toolchain.
> If your default `java` is not 21, point `JAVA_HOME` at a JDK 21. Example (macOS + Homebrew):
> `export JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home`

### Setup

```bash
git clone https://github.com/wfukatsu/report-studio.git
cd report-studio

npm install                                                       # frontend deps
cp server/scalardb.properties.example server/scalardb.properties  # dev uses SQLite; no extra config
```

### Run

```bash
npm run dev:full     # frontend + backend together
# or individually
npm run dev          # frontend (http://localhost:5173)
npm run dev:backend  # backend  (http://localhost:8080)
```

### Log in

Open `http://localhost:5173`.

| User ID | Password |
|---------|----------|
| `admin` | `changeme` (default) |

> **⚠ Security:** do not expose the app with the default password. Change it from the
> admin screen after first login, or set the `ADMIN_PASSWORD` environment variable
> before the first start. See [SECURITY.md](./SECURITY.md).

## Commands

### Frontend

```bash
npm run dev              # dev server (http://localhost:5173)
npm run build            # type-check + build (dist/)
npm run lint             # ESLint
npm test                 # tests (watch mode)
npm test -- --run        # tests (single run)
npm run test:coverage    # coverage (ratchet thresholds — fails on regression)
npm run typecheck:native # TS7 native tsc per-project type check
npm run storybook        # Storybook (http://localhost:6006)
npm run generate:schema  # regenerate JSON Schema, element-types.json & element-catalog.json
```

### Backend

```bash
npm run dev:backend                 # start backend (http://localhost:8080)
npm run test:backend                # backend tests
cd server && ./gradlew installDist  # distribution build (server/build/install/ — same path as the Docker build)
```

### MCP Server & CLI

```bash
# MCP server (local stdio for Claude Desktop / Cursor / Claude Code, or shared Streamable HTTP)
npm run mcp:stdio        # start local stdio MCP server
npm run mcp:http         # start shared stateless Streamable HTTP MCP server (default http://127.0.0.1:3100/mcp)
npm run test:mcp         # run MCP protocol & HTTP Bearer isolation tests

# Official CLI (templates, atomic PATCH /ops, visual preview, PDF/Excel, scoped PAT auth)
npm run cli -- --help
# Agent-oriented commands: templates summary/outline (low-token projections),
#   templates edit --ops (atomic server PATCH /ops with auto-snapshot & --dry-run),
#   templates versions list/snapshot/restore (undo), templates delete --yes,
#   preview (rendered page image with live data/variant), pdf --variant, excel,
#   documents list, products list, tenant get, tokens create --preset ai-edit|readonly|standard,
#   evaluate, bindings resolve, schema list/infer, jobs cancel
```

See [docs/ai-integration.md](docs/ai-integration.md) and [scripts/cli/README.md](scripts/cli/README.md). A Claude Code team skill lives in [.claude/skills/report-studio/](.claude/skills/report-studio/).

## Environment Variables

Excerpt of the main variables. See [docs/setup.md](docs/setup.md#環境変数) (Japanese) for the full list.

| Variable | Default | Description |
|----------|---------|-------------|
| `ADMIN_PASSWORD` | _(unset; `changeme` on first boot)_ | Initial admin password (preserved across restarts when unset; resets only when explicitly provided) |
| `ALLOWED_ORIGIN` | _(unset)_ | Allowed CORS / CSRF origin (non-localhost value automatically disables local dev origins) |
| `TRUSTED_PROXIES` | _(unset)_ | Comma-separated reverse-proxy IPs/CIDRs trusted for `X-Forwarded-For` / `X-Real-IP` |
| `LOGIN_RATE_LIMIT_MAX` | `5` | Max login attempts (per IP / 5 min) |
| `LOGIN_RATE_LIMIT_WINDOW_MS` | `300000` | Rate-limit window (ms) |
| `OIDC_ISSUER` | _(unset)_ | Issuer URL that enables Keycloak (OIDC) login (e.g. `https://kc.example.com/realms/report-studio`). Built-in auth only if unset. See [docs/setup.md](docs/setup.md#keycloakoidcログインの併用) (Japanese) |
| `OIDC_INTERNAL_ISSUER` | same as `OIDC_ISSUER` | URL the server uses to reach Keycloak (e.g. a Docker-internal hostname); used only for discovery / token / JWKS |
| `OIDC_CLIENT_ID` / `OIDC_CLIENT_SECRET` | _(unset)_ | OIDC client ID / secret (no secret needed for a public client + PKCE) |
| `OIDC_ADMIN_ROLE` | `report-studio-admin` | IdP role mapped to the `admin` role |
| `OIDC_PROVIDER_NAME` | `Keycloak` | IdP name shown in the UI |
| `OIDC_LINK_LOCAL_USERS` | `false` | `true` lets a user signed in with a local account explicitly link their Keycloak account from Account Settings |
| `AUTH_MODE` | `local` (`both` when `OIDC_ISSUER` is set) | Login methods offered: `local` (ID/password only) / `oidc` (Keycloak only) / `both`. `oidc`/`both` fail at startup if `OIDC_*` is incomplete. `keycloak` is an alias of `oidc` |
| `WEBHOOK_SECRET_KEY` | _(unset)_ | Encryption key for webhook secrets and BYOK AI API keys (32-byte Base64, e.g. `openssl rand -base64 32`). Stored in plaintext with a startup warning if unset |
| `AI_PROVIDER` | _(unset)_ | Built-in AI chat provider (`openai` / `anthropic` / `gemini` / `openai_compatible`); Admin UI settings take precedence |
| `AI_API_KEY` | _(unset)_ | API key for the built-in AI chat provider (optional for local `openai_compatible` gateways such as Ollama) |
| `AI_MODEL` / `AI_BASE_URL` | provider default / _(unset)_ | Model ID and optional custom base URL (`https://` or `http://localhost` / `.local`) for the built-in AI chat |
| `MAX_TEMPLATE_VERSIONS` | `50` | Maximum stored version snapshots per template (oldest pruned automatically) |
| `MCP_HOST` / `MCP_PORT` / `MCP_TIERS` | `127.0.0.1` / `3100` / `read,write` | Bind address, port, and permission tiers for the Streamable HTTP MCP server (`npm run mcp:http`) |
| `LOG_LEVEL` | `INFO` | Root log level (`TRACE`/`DEBUG`/`INFO`/`WARN`/`ERROR`) |
| `LOG_FORMAT` | _(unset)_ | `json` emits one JSON object per line (structured logs); human-readable pattern otherwise |

## Documentation

| Document | Contents |
|----------|----------|
| [Architecture](docs/architecture.md) | System structure and data flow |
| [Design](docs/design.md) | Component design and key patterns |
| [OpenAPI spec](docs/openapi.yaml) | Machine-readable REST API spec (entry point for PAT/Bearer external use) |
| [AI Integration Guide](docs/ai-integration.md) | MCP server (`stdio` / Streamable HTTP), built-in AI chat (BYOK), scoped PATs, and CLI |
| [Observability](docs/observability.md) | Health checks, metrics, logging |
| [User Manual](docs/user-manual.md) | Operations and features |

## Contributing

See [CONTRIBUTING.md](./CONTRIBUTING.md) for dev setup, branch workflow, PR conventions,
and testing policy. Bug reports, feature proposals, and PRs are welcome. Report security
vulnerabilities via [SECURITY.md](./SECURITY.md), not public issues.

If you use Report Studio, please consider adding your organization to
[ADOPTERS.md](./ADOPTERS.md) (self-reported, no telemetry).

## License

[Apache License 2.0](./LICENSE)

See [docs/license-audit.md](./docs/license-audit.md) for the third-party dependency
license audit.
