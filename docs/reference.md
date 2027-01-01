# Ledgerline reference

The detailed behaviour of every part of Ledgerline, for engineers integrating with it or changing it. Start with
the [README](../README.md) for the overview; design reasons are in the [ADRs](adr/0001-record-architecture-decisions.md)
and operating procedures in the [runbook](runbook.md).

> [!IMPORTANT]
> SpecShield Labs internal demonstration. **Synthetic data only.** Not a production payment system and not PCI DSS
> scoped.

Contents: [Stack](#stack) · [Operations console](#operations-console) · [API](#api) ·
[MockPay and webhooks](#mockpay-and-webhooks) · [Merchant notifications](#merchant-notifications-transactional-outbox) ·
[Security](#security) · [Evidence and quality gates](#evidence-and-quality-gates) · [Observability](#observability) ·
[Domain model](#domain-model) · [Ledger and reconciliation](#ledger-and-reconciliation) ·
[Database schema](#database-schema)

## Stack

Profiles: `local` (default, PostgreSQL on localhost), `test` (Testcontainers), `prod` (all settings from
environment variables `LEDGERLINE_DB_URL`, `LEDGERLINE_DB_USER`, `LEDGERLINE_DB_PASSWORD`, plus the secrets and
accounts listed under [Security](#security)).


| Area | Choice |
|---|---|
| Runtime | Java 25 (LTS), Spring Boot 4.0.11 |
| Build | Maven 3.10.2 via `./mvnw` |
| Database | PostgreSQL 17, Flyway migrations |
| API docs | springdoc-openapi 3.0.3 (`/v3/api-docs`, `/swagger-ui.html` outside `prod`) |
| Observability | Actuator `health`, `info`, `prometheus` |
| Console | React 19, TypeScript (strict), Vite 8, TanStack Query, React Router, Tailwind CSS 4, Radix UI, lucide |
| Tests | JUnit 6, Testcontainers 2, ArchUnit, jqwik, WireMock, REST Assured; Vitest, Testing Library, MSW, Playwright, axe |
| Quality | JaCoCo and PIT (both gated), Spotless, CodeQL, OpenSSF Scorecard, Trivy, OWASP ZAP, CycloneDX SBOM |
| Observability | Micrometer Observation, OpenTelemetry tracing (OTLP export when configured), ECS JSON logs in `prod` |
| Load testing | k6 |

## Operations console

`docker compose up --build`, then open **http://localhost:8080**. The console runs the chaos scenarios and shows,
live, what the service does with them:

- **Scenarios** (left): the eight failure modes, each with what to watch for. A run opens its new order.
- **Orders**: id, merchant reference, amount, status (text and icon, not colour alone), last update; filter by status.
- **Order timeline**: inbox, audit log and outbox merged, labelled Received, Applied, Deduplicated, Stale (out of
  order), Signature rejected, Notification queued, Retry scheduled (with the next attempt), Outbox delivered,
  Dead-lettered. It refreshes every second while a scenario runs, every 5 s otherwise.
- **Outbox** (sign in as VIEWER or ADMIN; local accounts in [Security](#security)): attempts, last error, next attempt;
  ADMINs can replay dead letters after a confirmation.
- **Reconciliation** (`/recon?view=&run=&break=`, reloadable): pick one of the 13 scenarios and a bank format and
  run it.
  - The **dashboard** shows the run's figures: auto-match rates, open breaks, amount in transit, the unexplained
    difference per clearing account (red, with an icon and the text "Unexplained", when not zero), invariants passed
    and data freshness.
  - The dashboard also shows the three sources (ledger balances, the MockPay file and the bank statement, each with a
    link to its raw file), the L1 → L2 → L3 matching layers and the open breaks by age.
  - **Advance bank day** delivers the scenario's next statement.
  - The **break queue** lists the run's breaks with amount, expected → actual, age and bucket, SLA (with "Breached"),
    owner, status and suggestion. It filters by status, type and layer (on the server), and by owner and breached SLA
    (in the browser).
  - A **break** (`&break=<id>`, over any view) opens a drawer.
    - The header shows the type, layer, severity, status, owner, age and SLA.
    - The evidence grid puts the ledger, the MockPay settlement line and the bank line side by side. A differing cell
      is marked "≠" with the signed delta, and a missing side says "Not present".
    - "Why it broke" lists the rules R1 to R4 that were tried. The drawer also shows the candidates, the ledger effect
      per clearing account and the trail of events.
    - Signed in as an ADMIN, you can assign the break, propose a resolution (a note is required; codes that need
      approval say so) and approve or reject a proposal. The admin who proposed a resolution cannot approve it
      (four-eyes): the console says so and disables Approve, and the API refuses it with
      `urn:ledgerline:problem:recon-four-eyes-violation`. Sign in as `local-checker` to approve locally.
  - **Invariants** lists I1 to I10 with status, expected and actual figures and how each is checked, then the trial
    balance with its totals.
  - **Report** shows the daily report in the same nine sections as its Markdown, with Markdown, CSV and JSON
    downloads. An ADMIN prepares it, and a different ADMIN reviews and locks it. Once locked, it shows the reviewer,
    the time and the SHA-256 of the frozen Markdown.
- **Metrics strip**: webhooks received, events applied, duplicates blocked, signatures rejected, outbox pending
  (`GET /api/v1/stats`, the same meters as `/actuator/prometheus`, counted since the instance started).
- **How it works**: the architecture diagram and links to the ADRs.

Light and dark follow the system setting; it works with a keyboard and down to 360 px wide. Tests: Vitest unit tests
(`LL-F01`..`LL-F05`) and Playwright end-to-end tests (`LL-E01`..`LL-E07`, including axe accessibility checks and phone
screenshots) run in CI. Details in [ops-console/README.md](../ops-console/README.md).

## API

Base path `/api/v1`. The full contract is [`docs/openapi.json`](openapi.json) (OpenAPI 3.1, generated by the
build and checked in CI); a running app also serves it at `/v3/api-docs` and Swagger UI at `/swagger-ui.html`.
There is no authentication: this is a demonstration with synthetic data.

| Method | Path | Purpose | Success |
|---|---|---|---|
| `POST` | `/api/v1/orders` | Create an order (needs `Idempotency-Key`) | `201` + `Location` |
| `GET` | `/api/v1/orders/{id}` | Read one order | `200` |
| `GET` | `/api/v1/orders?status=&page=&size=` | List, newest first; `size` at most 100 | `200` |
| `POST` | `/api/v1/orders/{id}/pay` | Ask MockPay to start a payment (needs `Idempotency-Key`) | `202` |
| `POST` | `/api/v1/orders/{id}/cancel` | Cancel a `CREATED` order (needs `Idempotency-Key`) | `200` |
| `GET` | `/api/v1/orders/{id}/timeline` | Audit log and provider events, oldest first | `200` |

```bash
# Create (repeat it: same 201 body, plus "Idempotent-Replayed: true")
curl -i -X POST localhost:8080/api/v1/orders -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: demo-order-0001' \
  -d '{"merchantRef":"synthetic-order-1001","amountMinor":2599,"currency":"USD"}'

# Read one
curl localhost:8080/api/v1/orders/$ORDER_ID

# List
curl 'localhost:8080/api/v1/orders?status=CREATED&page=0&size=10'

# Request payment
curl -X POST localhost:8080/api/v1/orders/$ORDER_ID/pay -H 'Idempotency-Key: demo-pay-0001'

# Cancel
curl -X POST localhost:8080/api/v1/orders/$ORDER_ID/cancel -H 'Idempotency-Key: demo-cancel-0001'

# Timeline
curl localhost:8080/api/v1/orders/$ORDER_ID/timeline
```

### Idempotency

State-changing `POST`s require `Idempotency-Key` (8 to 128 characters, `[A-Za-z0-9_-]`). The key is bound to a
SHA-256 of method, path and canonical JSON body (keys sorted, whitespace ignored). Keys expire after 24 hours and
an hourly job deletes them.

| Situation | Response |
|---|---|
| First request | Executed; the response (status, body, `Content-Type`, `Location`) is stored |
| Same key, same request, completed | Stored response replayed byte for byte, with `Idempotent-Replayed: true` |
| Same key, different request | `422` `idempotency-key-reuse` |
| Same key while the first is still running | `409` `idempotency-request-in-progress`, `Retry-After: 1` |
| First request failed with 5xx | Nothing stored; retrying with the same key executes again |
| First request failed with 4xx | Stored and replayed like a success |

Known limitation: claiming the key, the business transaction and storing the response are separate
transactions. If the process dies between the business commit and storing the response, the key stays
`IN_PROGRESS` (409) until it expires.

### Errors and tracing

Every error is RFC 9457 `application/problem+json` with `type`, `title`, `status`, `detail`, `instance` and
`correlationId`. Types are stable URNs such as `urn:ledgerline:problem:order-not-found`; branch on `type`.
Send `X-Request-Id: <uuid>` to choose the correlation id (anything else is replaced by a generated UUID); it is
echoed on the response, written to every log line of the request and stored on audit rows.

## MockPay and webhooks

MockPay is an in-process payment-provider **simulator** (`ledgerline.mockpay.enabled`, on in the `local`
profile). It never contacts a real payment network. `POST /pay` records the payment in MockPay's own
`mockpay_ledger` and, after the transaction commits, sends real HTTP webhooks from a virtual thread to
`/webhooks/mockpay`: `PAYMENT_INITIATED` at once, then `PAYMENT_SUCCEEDED` (or `PAYMENT_FAILED`, see
`ledgerline.mockpay.default-outcome`) after 300 to 800 ms. A 5xx or unreachable receiver is retried with
exponential backoff.

```json
{"id":"evt_...","type":"PAYMENT_SUCCEEDED","created":1768471200,"sequence":2,
 "data":{"orderId":"...","amountMinor":2599,"currency":"USD","paymentId":"mp_..."}}
```

`data.paymentId` is MockPay's synthetic payment id (`mp_` + 24 hex characters, the same id as in `mockpay_ledger`).
The receiver books it on the journal entry; it is optional, so an event without it is still accepted.

Each delivery is signed like Stripe's: `MockPay-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256 of "t.body">`,
with one `v1` per configured secret during rotation.

The receiver verifies the raw bytes (constant-time compare, 300 s tolerance), stores the event in the inbox and,
in the same transaction, locks the order and applies its pending events in sequence order. Responses:

| Delivery | Response | Inbox outcome |
|---|---|---|
| Valid, applied (or waiting for an earlier event) | `200 {"received":true}` | `APPLIED` (or pending) |
| Already stored | `200 {"received":true,"duplicate":true}` | unchanged |
| Unknown event type | `200` | `IGNORED` |
| Order not found yet | `200` | `ORPHAN`, retried every 30 s for 1 h |
| Bad, expired or missing signature | `400` `invalid-signature` | `REJECTED` (synthetic id) |
| Validly signed but not an event | `400` `malformed-event` | none |
| Unexpected failure | `500`, everything rolled back | none (the provider retries) |

Metrics (Prometheus): `ledgerline_webhook_received_total`, `_applied_total`, `_duplicates_total`,
`_stale_total`, `_rejected_total{reason}`, `_failures_total`, and the timer `ledgerline_webhook_processing_seconds`.
Every 5 minutes, reconciliation compares MockPay's ledger with order statuses and records differences as
`RECONCILIATION_MISMATCH` audit rows. The design choices are in
[ADR 0002](adr/0002-webhook-signature-and-inbox.md).

Configuration: `ledgerline.webhook.mockpay.secrets` (receiver; required, at least 32 characters each; in `prod`
from `LEDGERLINE_MOCKPAY_WEBHOOK_SECRETS`, comma separated) and `ledgerline.mockpay.signing-secrets` (simulator).
The values in `application.yml` are synthetic local and test values.

## Merchant notifications (transactional outbox)

When an order becomes `PAID`, `PAYMENT_FAILED`, `REFUNDED`, `PARTIALLY_REFUNDED` or `CANCELLED`, an `outbox` row
is written **in the same transaction** as the change, so the notification exists if and only if the change
commits. The relay (`outbox.OutboxDispatcher`, every 500 ms) claims up to 20 due rows with
`FOR UPDATE SKIP LOCKED`, marks them `IN_FLIGHT`, and POSTs each to `ledgerline.merchant.url`:

```
POST <merchant url>
Content-Type: application/json
Ledgerline-Signature: t=1768471200,v1=<hex HMAC-SHA256 of "t.body">
Ledgerline-Event-Id: 42
Ledgerline-Delivery-Attempt: 1

{"id":"42","type":"order.paid","createdAt":"2026-01-15T10:00:00Z",
 "data":{"orderId":"...","merchantRef":"...","status":"PAID","previousStatus":"PAYMENT_PENDING",
         "amountMinor":2599,"refundedMinor":0,"currency":"USD","occurredAt":"2026-01-15T10:00:00Z"}}
```

- **2xx**: `DELIVERED`. Anything else, or no response within 3 s (connect timeout 2 s): the attempt is counted,
  `last_error` is stored, and the row is retried after an exponential backoff with full jitter (base 2 s, cap 1 h).
  After 8 attempts the row is `DEAD`.
- **At-least-once, unordered.** A row can be delivered more than once (crash recovery, lost acknowledgements), and
  notifications for one order can arrive out of order. **Receivers must deduplicate by `Ledgerline-Event-Id`**
  and use `status`/`occurredAt` rather than arrival order.
- **Crash recovery.** A watchdog returns rows `IN_FLIGHT` for more than 60 s to `PENDING`.
- **Verify the signature** on the raw body exactly as for MockPay webhooks, with the merchant secret
  (`ledgerline.merchant.signing-secrets`; in `prod` from `LEDGERLINE_MERCHANT_SIGNING_SECRETS`, with the URL from
  `LEDGERLINE_MERCHANT_URL`).

Operator endpoints (HTTP Basic; see [Security](#security); the authenticated user is recorded in the audit log):

```bash
# List, newest first; filter by PENDING, IN_FLIGHT, DELIVERED or DEAD (VIEWER or ADMIN)
curl -s -u local-viewer:local-dev-only-viewer-password 'localhost:8080/api/v1/admin/outbox?status=DEAD'
# Send a DEAD message again (ADMIN; attempts reset; OUTBOX_REPLAYED audit row with actor operator:local-admin)
curl -s -u local-admin:local-dev-only-admin-password -X POST localhost:8080/api/v1/admin/outbox/42/replay \
  -H 'Idempotency-Key: replay-42-0001'
```

In the `local` profile the notifications go to a built-in **demo merchant**, `POST /demo/merchant-sink`, which
verifies the signature, deduplicates by event id and records what it received (`GET /demo/merchant-sink`). The
merchant-down and merchant-slow chaos scenarios make it fail (500) or answer slowly for 2 minutes. It is off in `prod` and not
part of the OpenAPI document.

Metrics (Prometheus): `ledgerline_outbox_pending`, `ledgerline_outbox_oldest_pending_age_seconds`,
`ledgerline_outbox_delivered_total`, `ledgerline_outbox_failed_total{reason}`, `ledgerline_outbox_dead_total`,
`ledgerline_outbox_watchdog_released_total` and the timer `ledgerline_outbox_delivery_seconds{outcome}`. Why an
outbox rather than dual-write, why no broker yet, and how to move to Kafka or SQS:
[ADR 0003](adr/0003-transactional-outbox.md).

## Security

| Who | May use |
|---|---|
| Anyone (rate limited) | the console (`/`, `/outbox`, `/recon`, `/assets/**`), `GET/POST /api/v1/orders/**`, `/api/v1/chaos/**`, `/api/v1/meta`, `/api/v1/stats`, `/actuator/health`, `/actuator/info`, `/v3/api-docs`, Swagger UI |
| Signed callers | `POST /webhooks/mockpay` (MockPay HMAC), `/demo/merchant-sink` (Ledgerline HMAC) |
| `VIEWER` (HTTP Basic) | `GET /api/v1/admin/**`, `/actuator/prometheus` |
| `ADMIN` (HTTP Basic) | everything above, plus `POST /api/v1/admin/outbox/{id}/replay`, `POST /api/v1/admin/reset` the break actions under `POST /api/v1/admin/recon/breaks/{id}/…`, and report prepare and review under `POST /api/v1/admin/recon/runs/{id}/…` |

Everything else is `403`. An anonymous request to an admin path is `401` with `WWW-Authenticate: Basic`. Both are
problem+json.

- **Accounts** come from configuration as **BCrypt hashes**, never passwords. In `prod`:
  `LEDGERLINE_ADMIN_USERNAME` and `LEDGERLINE_ADMIN_PASSWORD_HASH`, and the second ADMIN (the checker, who approves
  another admin's break resolution) `LEDGERLINE_CHECKER_USERNAME` and `LEDGERLINE_CHECKER_PASSWORD_HASH` (all
  required; startup fails without them), and optionally `LEDGERLINE_VIEWER_USERNAME` and `LEDGERLINE_VIEWER_PASSWORD_HASH`. Make a hash with, for example,
  `htpasswd -nbBC 12 "" 'your-password' | cut -d: -f2`. The `local` and `test` profiles contain synthetic accounts
  whose passwords are written next to them in `application.yml`; they are not secrets.
- **Rate limits** (Bucket4j, in memory, per instance, per client IP): 240 requests per minute to the API and its
  documentation (the console polls; one visitor uses at most about 150 per minute), 10 chaos scenario starts per
  minute. Over the limit: `429` problem+json with `Retry-After`.
  Webhooks are authenticated by signature and not limited. Limits apply before authentication, so floods with bogus
  credentials cost no BCrypt work. With N instances the effective limit is N times higher.
- **Client IP.** `X-Forwarded-For` is trusted only when the TCP peer is in `LEDGERLINE_TRUSTED_PROXIES` (comma
  separated CIDRs of the Fly.io or Cloudflare proxies in front of the app), and is then read from the right. Unset,
  the header is ignored. The proxy ranges for a given deployment must be configured there; none are built in.
- **Headers** on every response: `Strict-Transport-Security: max-age=31536000; includeSubDomains`,
  `X-Content-Type-Options: nosniff`, a `Content-Security-Policy` allowing only this origin (scripts, styles, images,
  API calls) with `frame-ancestors 'none'`, `X-Frame-Options: DENY`, `Referrer-Policy: strict-origin-when-cross-origin`,
  `Permissions-Policy` (camera, microphone, geolocation, payment, usb off) and `Cross-Origin-Opener-Policy: same-origin`.
- **CORS**: `/api/**` from `https://www.specshieldlab.com` (plus `http://localhost:5173`, `:3000`, `:4321` and `:4322` in `local`),
  methods GET and POST, no credentials.
- **CSRF** protection is off only for `/api/**`, `/webhooks/**` and the demo merchant: they use no cookies or sessions,
  and every state-changing API call needs the `Idempotency-Key` header, which a browser cannot send cross-origin
  without a CORS preflight.
- **Request bodies** are at most 64 KiB (`413`, also for chunked bodies) and must be JSON (`415`).

## Evidence and quality gates

Every number about this project is produced by a CI run, never typed in. On each push to `main` the `evidence` job
writes **[evidence/latest.json](https://specshield-io.github.io/ledgerline/evidence/latest.json)** to GitHub Pages,
next to the [Playwright](https://specshield-io.github.io/ledgerline/reports/playwright/),
[JaCoCo](https://specshield-io.github.io/ledgerline/reports/jacoco/) and
[PIT](https://specshield-io.github.io/ledgerline/reports/pit/) reports and the
[SBOM](https://specshield-io.github.io/ledgerline/evidence/bom.json):

```json
{"repo": "...", "gitSha": "...", "builtAt": "...",
 "tests": {"unit": 0, "integration": 0, "e2e": 0, "total": 0, "failed": 0},
 "coverage": {"line": 0.0, "domain": 0.0}, "mutation": {"score": 0.0},
 "load": {"p95ms": 0.0, "rps": 0.0, "errors": 0, "environment": "GitHub-hosted runner (...), N vCPU, docker compose"},
 "scans": {"codeql": "pass|fail", "trivyCritical": 0, "zapHigh": 0}, "sbomUrl": "..."}
```

(Shape only; the zeros are placeholders.) `evidence/assemble.mjs` parses surefire/failsafe and Playwright JUnit
XML, `jacoco.xml`, PIT's `mutations.xml`, the k6 summary and the Trivy and ZAP JSON reports. A value it cannot
measure is `null` ("not measured"), never a default; LL-N08 tests this with fixture reports. Test counts, coverage,
mutation score and the Trivy count come from the same commit; load, ZAP and CodeQL from their latest scheduled or
manual run on `main` (linked under `sources`).

| Gate | ID | When | Fails when |
|---|---|---|---|
| Unit + integration tests, coverage | LL-N03 | every push and PR | any test fails; line coverage below 90 % overall or 90 % in `domain` (JaCoCo) |
| Mutation testing (PIT, unit tests) | LL-N02 | nightly, on demand, every push to `main` | mutation score below 70 % on `domain`, `webhook`, `outbox`, `application` |
| Load test (k6, 200 webhooks/s, 20 % duplicates) | LL-N01 | on demand (`load-test.yml`) | failed requests ≥ 0.1 %, p95 ≥ 150 ms, or an event applied twice |
| OWASP ZAP baseline | LL-N04 | weekly, on demand | any High alert (accepted findings: `.zap/rules.tsv`) |
| Trivy image scan | LL-N05 | every push and PR | any CRITICAL vulnerability |
| CodeQL (Java, TypeScript) | | every push, PR, weekly | GitHub code scanning alerts |
| OpenSSF Scorecard | | push to `main`, weekly | (score published, badge in the README) |
| Fresh clone (`fresh-clone`) | LL-N06 | every push and PR | not healthy within 180 s of `docker compose up -d` on a clean runner, or the curl scenario fails |
| Production container (`container`) | HOST-T01..T03 | every push and PR | `docker-compose.prod.yml` app not healthy within 60 s, image user not UID 10001 or root filesystem writable, compressed image 300 MB or larger, invalid Caddyfile, ADMIN hash not working, or no backup dump |
| Infrastructure (`infra`) | HOST-T06, HOST-T07 | every push and PR | `terraform fmt`, `terraform validate` (with the committed lock files) or `tflint` fails; Trivy config scan finds a HIGH or CRITICAL misconfiguration in `infra/` |
| Synthetic journey (`synthetic.yml`) | HOST-T05 | every 30 minutes | LL-E01 fails against production twice in a row; an issue labelled `synthetic-check` is opened (closed by the next pass) |
| Deploy smoke test (`deploy.yml`) | HOST-T04 | every deploy of main to AWS | the public URL does not report the deployed commit, or a happy-path payment is not `PAID` within 10 s; the previous task definition is redeployed |
| Link check (`link-check`, lychee) | | every push and PR | any broken link or `#anchor` in any Markdown file |

The CycloneDX SBOM is attached as `bom.json` to every GitHub release; pushing a `vX.Y.Z` tag creates the release
from its `CHANGELOG.md` section (`release-sbom.yml`).

Run them locally:

```bash
./mvnw verify                                               # tests + JaCoCo gate
./mvnw -Pmutation -Dskip.frontend test-compile pitest:mutationCoverage   # PIT, report in ledgerline-api/target/pit-reports
docker compose -f docker-compose.yml -f docker-compose.perf.yml up --build --wait && perf/run.sh   # k6 + DB check
node --test evidence/assemble.test.mjs                      # LL-N08
```

## Observability

- **Tracing**: Micrometer Observation with the OpenTelemetry bridge (`spring-boot-starter-opentelemetry`). Custom
  spans `webhook.verify`, `webhook.process` and `outbox.deliver` (also timers of the same name in Prometheus), on top
  of HTTP server and JDBC observations. Set `OTEL_EXPORTER_OTLP_ENDPOINT` (and `OTEL_EXPORTER_OTLP_HEADERS`, for
  example for Grafana Cloud) to export spans and metrics over OTLP/HTTP; unset, nothing is exported. Every request is
  sampled (`management.tracing.sampling.probability`).
- **Logs**: in `prod`, one JSON object per line in Elastic Common Schema, with `correlationId` (the `X-Request-Id`),
  `traceId`, `spanId` and, where an order is involved, `orderId`. Other profiles log text with
  `[correlationId] [traceId]` on every line.
- **Metrics**: `/actuator/prometheus` (VIEWER or ADMIN), and `GET /api/v1/stats` for the console.

## Domain model

All money is `long` minor units (cents) in `USD`; all times are UTC `Instant`s. The domain package
(`com.specshield.ledgerline.domain`) has no Spring, JPA or web dependencies (ArchUnit rule LL-A01).

`OrderStateMachine.apply(order, event)` returns `Applied(newStatus)`, `Stale(reason)` or `Ignored(reason)`, or
throws `IllegalTransitionException`. Checks run in this order:

1. Order `CANCELLED`: every event is **Ignored**.
2. Event sequence at or below the last applied sequence: **Stale** (out of order or replayed).
3. `PAYMENT_FAILED` once the order is `PAID`, `PARTIALLY_REFUNDED` or `REFUNDED`: **Stale**.
4. Transitions:

| From | Event | To |
|---|---|---|
| `CREATED` | `PAYMENT_INITIATED` | `PAYMENT_PENDING` |
| `PAYMENT_PENDING` | `PAYMENT_SUCCEEDED` | `PAID` |
| `PAYMENT_PENDING` | `PAYMENT_FAILED` | `PAYMENT_FAILED` |
| `PAYMENT_FAILED` | `PAYMENT_SUCCEEDED` | `PAID` |
| `PAID` / `PARTIALLY_REFUNDED` | `REFUND_SUCCEEDED` | `PARTIALLY_REFUNDED` (amount below refundable) or `REFUNDED` (equal) |
| `CREATED` | `cancel()` | `CANCELLED` |

Anything else, including a refund above the refundable amount, throws. `OrderStateMachineMatrixTest` (LL-U05)
pins every (status, event) pair.

**Event ordering.** Because a lower sequence is Stale, applying events in arrival order would lose an
out-of-order refund (refund #5 first makes #4 Stale). `OrderEventSequencer` is the single place that applies an
order's pending events: it drops repeated `providerEventId`s, sorts by sequence, applies up to the next expected
sequence and leaves events after a gap waiting. It assumes provider sequences have no gaps; an event that keeps
waiting means a missing predecessor and must be surfaced, never applied out of order. The jqwik property LL-P01
drives this sequencer through 1000 generated histories, each duplicated (0 to 4 extra copies per event) and
shuffled, and checks it reaches the same final status and refunded amount as the canonical history.

## Ledger and reconciliation

A double-entry ledger and a daily three-way reconciliation: the ledger against the MockPay settlement file against
the SYNTHETIC BANK statement. Design: [ADR 0007](adr/0007-three-way-reconciliation-and-double-entry-ledger.md). The
ledger code is in `domain.ledger`, the matching, breaks, scenarios and file codecs in `domain.recon`, the bank
statement generator in `bank`, and the use cases in `application` (`LedgerService`, `ReconRunService`,
`BreakQueueService`, `ReconReportService`). Every file, account, fee and policy here is synthetic.

### Chart of accounts

Seeded by `V7__double_entry_ledger.sql` (`ledger_accounts`). The clearing accounts are the ones reconciliation
proves against an outside figure.

| Code | Name | Type | Normal side | Clearing |
|---|---|---|---|---|
| 1000 | Cash - Operating Bank (synthetic) | Asset | D | no, but proved against the bank (I9) |
| 1010 | Cash in Transit - MockPay Payouts | Asset | D | yes |
| 1100 | Processor Receivable - MockPay | Asset | D | yes |
| 1900 | Suspense - Unidentified Receipts | Asset | D | yes |
| 3000 | Opening Balance Equity | Equity | C | no |
| 4000 | Sales Revenue | Revenue | C | no |
| 4900 | Refunds and Chargebacks (contra-revenue) | Revenue | D | no |
| 6000 | Processor Fees | Expense | D | no |
| 6010 | Dispute Fees | Expense | D | no |
| 6020 | Bank Fees | Expense | D | no |
| 6900 | Reconciliation Write-offs | Expense | D | no |

### Posting rules

**Ledger.** A double-entry journal ([ADR 0007](adr/0007-three-way-reconciliation-and-double-entry-ledger.md))
records what each payment is worth, in package `domain.ledger`. Posting is **synchronous**: when a provider event is
applied, `LedgerService.postForTransition` books its entry in the same transaction as the order change, the audit
row and the outbox row, so an order cannot become `PAID` without its capture. A move into `PAID` from a non-paid
state books a `CAPTURE` (Dr 1100 Processor Receivable gross − fee, Dr 6000 Processor Fees, Cr 4000 Sales Revenue);
a refund books a `REFUND` for the refunded difference (Dr 4900 Refunds and Chargebacks, Cr 1100). Every other
transition books nothing. The fee comes from the synthetic MockPay schedule `ledgerline.ledger.fee-bps` (290) and
`fee-fixed-minor` (30 cents), rounded half up and waived when it would not be smaller than the gross amount.
Entries are idempotent on `(source_type, source_id)` (`PAYMENT_EVENT` and the provider event id), carry
`data.paymentId` from the webhook (MockPay always sends it), and belong to the processor account `ledgerline.ledger.processor-account-id`
(`mp_acct_live`). The demo seed posts `DEMO_SEED` entries for its paid and refunded orders.

Every entry type and its lines (`domain.ledger.PostingRules`). Journal lines store a positive amount and a side; the
database refuses an unbalanced entry at commit and any `UPDATE` or `DELETE` of either journal table.

| Entry type | Debit | Credit | Booked by |
|---|---|---|---|
| `OPENING_BALANCE` | 1000 | 3000 | scenario seed |
| `CAPTURE` | 1100 (gross − expected fee), 6000 (expected fee; no line when waived) | 4000 (gross) | a payment moving into `PAID`; scenario seed; a `MISSING_IN_LEDGER` adjustment |
| `REFUND` | 4900 | 1100 | a refund; scenario seed; a `REFUND_NOT_BOOKED` adjustment |
| `DISPUTE` | 4900 (amount), 6010 (dispute fee) | 1100 (amount + fee) | a `DISPUTE_NOT_BOOKED` adjustment |
| `FEE_ADJUSTMENT` | 6000 (fee higher than expected) or 1100 (lower) | 1100 or 6000 | a `FEE_MISMATCH` adjustment |
| `PAYOUT` | 1010 | 1100 | a `PAID` payout in a settlement file, or its notification |
| `PAYOUT_REVERSAL` | 1100 | 1010 | a `PAYOUT_REVERSAL_NOT_BOOKED` adjustment |
| `BANK_DEPOSIT` | 1000 | 1010 | a bank credit matched to a payout (R2, R4 or a manual match) |
| `BANK_FEE` | 6020 | 1000 | an `UNEXPECTED_BANK_DEBIT` adjustment |
| `UNIDENTIFIED_RECEIPT` | 1000 | 1900 | an unexpected bank credit |
| `WRITE_OFF` | the affected account (positive effect) or 6900 | 6900 or the affected account | an approved `WRITE_OFF` |
| `REVERSAL` | mirrors the reversed entry | | corrections |

The expected fee is `(gross × fee-bps + 5000) / 10000 + fee-fixed-minor` in integer cents (rounded half up), waived
when it would not be smaller than the gross. MockPay returns no fee on refunds.

### File formats

All synthetic approximations (ADR 0007, D6): real processor exports and bank files differ in detail. The samples
below were written by `ReconReportGoldenIT` for the `bad-day` scenario.

**MockPay itemized settlement CSV**, `mockpay_settlement_<account>_<yyyyMMdd>.csv`
([sample](samples/mockpay_settlement_mp_acct_7f3a9c21_20261224.csv)):

```text
automatic_payout_id,automatic_payout_effective_at,balance_transaction_id,created_utc,available_on_utc,reporting_category,payment_id,order_id,currency,gross,fee,net,description,trace_id,related_payout_id
```

* Signed decimals in dollars with 2 places, currency `usd`, `net = gross − fee`.
* `reporting_category` is `charge`, `refund`, `dispute`, `fee`, `payout` or `payout_reversal`.
* A payout row's `net` is minus the sum of its other rows' net (checked by R3), with a 15-digit `trace_id`.
* Rows without `automatic_payout_id` are unsettled and stay in the ending balance.
* A `payout_reversal` row names the failed payout in `related_payout_id`.

**MockPay balance summary CSV**, `mockpay_balance_<account>_<yyyyMMdd>.csv`, header
`category,currency,description,net_amount`, rows `starting_balance`, `activity`, `payouts`, `ending_balance`. It must
satisfy starting + activity − payouts = ending, or the file is rejected. (No sample file: its figures appear in the
report's roll-forward.)

**BAI2** (version 2, one account per file), `synthetic_bank_<account>_<yyyyMMdd>.bai2`
([sample](samples/synthetic_bank_000123456789_20261224.bai2)):

| Record | Use |
|---|---|
| `01` | File header: sender `SYNTHBK1`, receiver `LEDGERLN`, created 06:15 on the next business day |
| `02` | Group header: status 1 (update) or 3 (correction), as-of date, as-of modifier 2 (final previous-day) |
| `03` | Account `000123456789`, `USD`, with summary codes 010 opening ledger, 015 closing ledger, 100 total credits (+ count), 400 total debits (+ count) |
| `16` | Detail: type code, unsigned amount in cents, bank reference, customer reference, text |
| `88` | Continuation of the previous record (the payout trace) |
| `49`, `98`, `99` | Account, group and file trailers: control total (algebraic sum of every 03 and 16 amount) and record count |

Detail type codes used: 142 ACH credit, 165 preauthorized ACH credit (MockPay payouts), 698 miscellaneous fees,
699 miscellaneous debit. Codes 100 to 399 are credits and 400 to 699 debits. A MockPay payout carries the token
`PO-` + the first 8 hex characters of its id, uppercased, in the customer reference and the text.

**Bank CSV**, `synthetic_bank_<account>_<yyyyMMdd>.csv` ([sample](samples/synthetic_bank_000123456789_20261224.csv)):

```text
Posting Date,Value Date,Description,Amount,Currency,Type,Bank Reference,Customer Reference,Running Balance
```

Dates are `MM/dd/yyyy`, `Amount` is a signed decimal, and `Type` holds the BAI2 type code.

### Reconciliation sources


The demo has no real processor or bank. Two generators write the synthetic files that reconciliation reads, and
exist only when `ledgerline.recon.enabled` is `true`. The `local` and `demo` profiles set it; `test` and `prod` leave
it `false`.

* `mockpay.MockPaySettlementFileGenerator` writes MockPay's itemized settlement CSV
  (`mockpay_settlement_<account>_<yyyyMMdd>.csv`) and balance summary (`mockpay_balance_<account>_<yyyyMMdd>.csv`)
  from planned activity and payouts. Rows are grouped by payout and ordered by creation time. Each payout row's net is
  minus the sum of its rows' net, unless the plan overrides it. Rows without a payout are unsettled and stay in the
  ending balance. A balance transaction listed as a duplicate is written twice but counted once.
* `bank.SyntheticBankStatementGenerator` writes a "SYNTHETIC BANK" statement for account `000123456789` in BAI2
  (sender `SYNTHBK1`, receiver `LEDGERLN`, created at 06:15 on the next business day, as-of modifier 2) or CSV
  (`synthetic_bank_<account>_<yyyyMMdd>.bai2` or `.csv`). A group-status-3 correction is named
  `..._correction.bai2`. The type code gives each line's direction; closing = opening + credits − debits.

`application.SettlementIngestService` and `application.BankStatementIngestService` store the files as received, in one
transaction each:

* **Duplicates.** A file whose SHA-256 (of the itemized CSV, or of the statement) was seen before is not stored
  again. The ingest writes the audit row `RECON_FILE_DUPLICATE_IGNORED` and returns the stored file.
* **Validation.** A file that does not parse, whose balance summary does not tie, or whose BAI2 control totals are
  wrong is rejected (`ReconIngestException`) and nothing is stored.
* **Ingest.** Each stored file writes `RECON_FILE_INGESTED` (actor `recon`, with the file name, digest and row
  count).
* **Settlement payouts.** Each `PAID` payout in a settlement file is booked as `PAYOUT` (Dr 1010 / Cr 1100, source
  `SETTLEMENT_PAYOUT`), unless a `PAYOUT` entry for that payout already exists, for example from a payout
  notification. A payout that a later file reports again keeps its first row.
* **Bank statements.** A CSV statement takes its account and date from its file name. A BAI2 correction
  supersedes the current statement for the same account and day (`superseded_by`, the only update made to these
  tables). Bank lines are matched and posted by the run ([Reconciliation runs](#reconciliation-runs)).

The settings are listed in [Configuration](#configuration); the formats in [File formats](#file-formats).

### Matching order

`domain.recon.ReconMatcher` is pure and deterministic. **Amount tolerance is zero**: a cent of difference is a break,
never a match. The rules, in the order they run:

| Rule | Layer | Matches | Otherwise |
|---|---|---|---|
| integrity | L1 | each balance transaction once | `DUPLICATE_SETTLEMENT_LINE` |
| R3 | L2 | each payout row equals −(sum of its other rows) | `PAYOUT_NETTING_DIFFERENCE` |
| R1 | L1 | settlement line ↔ journal entry by exact `payment_id` and entry type, same gross, fee and net | `AMOUNT_MISMATCH`, `FEE_MISMATCH`, `MISSING_IN_LEDGER`, `MISSING_AT_PROCESSOR`, `REFUND_NOT_BOOKED`, `DISPUTE_NOT_BOOKED`, `PAYOUT_REVERSAL_NOT_BOOKED` |
| R2 | L2 | `PAID` payout ↔ bank credit (type 165 or 142) that carries its `PO-…` token or trace id | on to R4 |
| R4 | L2 | payout ↔ unreferenced `MOCKPAY` credit of the same amount within the arrival window; scored | one candidate matches; several are `AMBIGUOUS_MATCH`; none is `PAYOUT_IN_TRANSIT` (or `PAYOUT_OVERDUE` once late) |
| leftovers | L2 | | `UNEXPECTED_BANK_CREDIT`, `UNEXPECTED_BANK_DEBIT` |
| L3 | L3 | I7 to I10 tie after open-break effects | `CLEARING_NOT_EXPLAINED`, `CASH_VARIANCE`, `SUSPENSE_AGED` |

R4 never picks between candidates: an operator matches one by hand (`MATCHED_MANUALLY`).

### Reconciliation runs


`application.ReconRunService` reconciles one processor account and business date. `createRun` records a `RUNNING`
run (audit `RECON_RUN_STARTED`, actor `recon`, `recon:<slug>` or `operator:<username>`). `execute(run, settlementFile,
bankStatement)` then works in one transaction, under the ShedLock lock `recon-run-<account>` (at most 2 minutes):

1. It runs `domain.recon.ReconMatcher`, which is pure and deterministic, with zero amount tolerance, over the
   account's CAPTURE, REFUND, DISPUTE and PAYOUT_REVERSAL entries, the file's lines and payouts and the
   statement's lines. The passes run in this order:
   * **Integrity:** duplicate balance transactions, and each payout against the net of its lines (R3).
   * **L1 R1:** each line against the journal by payment id and entry type, then journal captures and refunds the
     file does not have. One booked after the cutoff (22:00 UTC on the day before) is a reconciling item, not a break.
   * **L2 R2:** each PAID payout against a credit of type 165 or 142 that carries its `PO-…` token or trace id.
   * **L2 R4:** the payouts still unmatched against unreferenced `MOCKPAY` credits of the same amount, valued from
     the expected arrival date to 2 business days later. Score = 100 − 10 per business day late − 20 without a
     reference. More than one candidate is `AMBIGUOUS_MATCH`, and the matcher never picks one.
   * **Leftover bank lines:** any credit or debit left unmatched.
2. It stores the matches (`recon_matches`). It books each bank match as `BANK_DEPOSIT` (Dr 1000 / Cr 1010) and each
   unexpected credit as `UNIDENTIFIED_RECEIPT` (Dr 1000 / Cr 1900). Both have source `BANK_LINE` with the bank line
   id, so a repeat books nothing.
3. It stores the breaks (`recon_breaks`), each with an `OPENED` event in `recon_break_events`. A break is due at
   23:59:59 UTC, its SLA in business days after the day it opened; an in-transit payout is due by its expected-by date.
4. **L3:** it evaluates I1 to I10. A failed I7 or I8 opens `CLEARING_NOT_EXPLAINED`, I9 `CASH_VARIANCE` and I10
   `SUSPENSE_AGED`.
5. It stores the run's figures in `recon_runs.stats` and completes the run (`RECON_RUN_COMPLETED`). The figures are:
   eligible and auto-matched counts and cents, match rates in integer basis points, open breaks, in-transit cents,
   the unexplained difference per invariant, and the invariant counts.

A run that fails is rolled back and marked `FAILED` with the first 500 characters of the error
(`RECON_RUN_FAILED`). A second run of the same account while the lock is held is rejected
(`ReconRunInProgressException`) and marked `FAILED`; runs of different accounts can run in parallel.

Breaks are classified by the [taxonomy](#break-taxonomy), and explain differences through their
[ledger effects](#ledger-effects-and-the-unexplained-difference).

`rerunBankLayer(run, statement)` reruns the bank passes and L3 of a completed run against a later statement, under the
same lock. Payouts and bank lines matched before stay matched. An in-transit payout that now matches is
`AUTO_CLEARED` as `MATCHED_LATE` (`RECON_BREAK_AUTO_CLEARED`). One whose window ended before the statement's date
becomes an `OPEN`, SEV2 `PAYOUT_OVERDUE` (`ESCALATED`). An L3 break whose invariant ties again is `AUTO_CLEARED`, and
the stats are recomputed.

### Break taxonomy

**SpecShield demo policy**, not an industry standard (`domain.recon.BreakType`, ADR 0007, D9). The SLA is in business
days from the day the break opened, due at 23:59:59 UTC. A break is raised to SEV1 when one of its effects, or its
actual − expected difference, reaches `sev1-threshold-minor`.

| Type | Layer | Severity | Owner | SLA (business days) |
|---|---|---|---|---|
| `MISSING_IN_LEDGER` | L1 | SEV2 | Engineering | 1 |
| `MISSING_AT_PROCESSOR` | L1 | SEV2 | Payments ops | 2 |
| `AMOUNT_MISMATCH` | L1 | SEV2 | Engineering | 2 |
| `FEE_MISMATCH` | L1 | SEV3 | Accounting | 5 |
| `REFUND_NOT_BOOKED` | L1 | SEV2 | Accounting | 2 |
| `DISPUTE_NOT_BOOKED` | L1 | SEV2 | Risk | 1 |
| `PAYOUT_REVERSAL_NOT_BOOKED` | L1 | SEV1 | Payments ops | 1 |
| `DUPLICATE_SETTLEMENT_LINE` | L1 | SEV3 | Payments ops | 5 |
| `PAYOUT_NETTING_DIFFERENCE` | L2 | SEV2 | Payments ops | 2 |
| `PAYOUT_IN_TRANSIT` | L2 | SEV4 | Payments ops | by its expected-by date |
| `PAYOUT_OVERDUE` | L2 | SEV2 | Payments ops | 1 |
| `PAYOUT_AMOUNT_MISMATCH` | L2 | SEV2 | Payments ops | 2 |
| `AMBIGUOUS_MATCH` | L2 | SEV3 | Payments ops | 2 |
| `UNEXPECTED_BANK_CREDIT` | L2 | SEV3 | Payments ops | 2 |
| `UNEXPECTED_BANK_DEBIT` | L2 | SEV2 | Payments ops | 1 |
| `CLEARING_NOT_EXPLAINED` | L3 | SEV1 | Engineering | 1 |
| `CASH_VARIANCE` | L3 | SEV1 | Accounting | 1 |
| `SUSPENSE_AGED` | L3 | SEV2 | Accounting | 2 |

### Ledger effects and the unexplained difference

Each break stores `ledger_effects`: signed, debit-positive cents on the accounts proved against an outside figure
(1000, 1010, 1100). The effect is what the ledger would move if the break were booked, so an open break explains
exactly the difference it causes. Examples: `FEE_MISMATCH` lowers 1100 by the extra fee, `REFUND_NOT_BOOKED` lowers
1100 by the refund, `UNEXPECTED_BANK_DEBIT` lowers 1000, and `PAYOUT_IN_TRANSIT` has none.

For each of 1100, 1010 and 1000:

```text
unexplained = ledger balance + sum of open-break effects on the account − outside figure
```

The outside figures are MockPay's ending balance (1100), the `PAID` payouts not yet at the bank (1010) and the bank's
closing ledger balance (1000). Open breaks and outstanding PSP or bank claims count; resolved breaks do not, because
their correction is already booked. An unexplained difference other than zero fails I7, I8 or I9 and opens an L3
break. The same figure appears in the run's stats, the console's "Unexplained" tile and section 1 of the report.

### Break lifecycle


Operators work breaks through `POST /api/v1/admin/recon/breaks/{id}/assign`, `/propose`, `/approve` and `/reject`.
These are ADMIN only, need an `Idempotency-Key`, and send the break's current `version`. The rules are pure, in
`domain.recon.BreakLifecycle` and `ResolutionPolicy` (ADR 0007, D10).

* **Assign:** `OPEN` → `INVESTIGATING`, with an owner team.
* **Propose:** from `OPEN` or `INVESTIGATING`, a code the break type allows (table below; the break detail lists
  them in `allowedResolutionCodes`).
  * A proposal resolves at once unless it needs approval. It needs approval when it is `BOOKED_ADJUSTMENT` or
    `WRITE_OFF`, or when its amount is at least `ledgerline.recon.approval-threshold-minor`. The codes that would need
    it are listed in `requiresApprovalFor`.
  * A proposal that needs approval waits in `PENDING_APPROVAL`.
* **Approve:** a different ADMIN only (four eyes, `recon-four-eyes-violation`). The break then resolves, or ends
  `WRITTEN_OFF` for a write-off.
* **Reject:** needs a note, clears the proposal, and returns the break to `INVESTIGATING`.
* **Final statuses:** `RESOLVED`, `WRITTEN_OFF` and `AUTO_CLEARED` accept nothing. A stale `version` or a
  transition that is not allowed is `409 recon-break-transition-invalid`.

Allowed resolution codes (`domain.recon.ResolutionPolicy`, a SpecShield demo policy). `MATCHED_LATE` is set only by
the system, when an in-transit payout arrives.

| Break type | Codes an operator may propose |
|---|---|
| `MISSING_IN_LEDGER`, `FEE_MISMATCH` | `BOOKED_ADJUSTMENT`, `PSP_ERROR_CLAIMED` |
| `MISSING_AT_PROCESSOR`, `AMOUNT_MISMATCH` | `PSP_ERROR_CLAIMED`, `WRITE_OFF` |
| `REFUND_NOT_BOOKED`, `DISPUTE_NOT_BOOKED`, `PAYOUT_REVERSAL_NOT_BOOKED` | `BOOKED_ADJUSTMENT` |
| `DUPLICATE_SETTLEMENT_LINE`, `PAYOUT_NETTING_DIFFERENCE` | `DUPLICATE_IGNORED`, `PSP_ERROR_CLAIMED` |
| `PAYOUT_OVERDUE` | `PSP_ERROR_CLAIMED`, `BANK_ERROR_CLAIMED` |
| `PAYOUT_AMOUNT_MISMATCH` | `BANK_ERROR_CLAIMED`, `PSP_ERROR_CLAIMED` |
| `AMBIGUOUS_MATCH` | `MATCHED_MANUALLY` (with `candidateRef`) |
| `UNEXPECTED_BANK_CREDIT` | `BANK_ERROR_CLAIMED` |
| `UNEXPECTED_BANK_DEBIT` | `BOOKED_ADJUSTMENT`, `BANK_ERROR_CLAIMED` |
| `PAYOUT_IN_TRANSIT`, `CLEARING_NOT_EXPLAINED`, `CASH_VARIANCE`, `SUSPENSE_AGED` | none: the system clears them when the money arrives or the balance ties |

Every action writes one `recon_break_events` row and one `audit_log` row in the same transaction. The audit kinds
are `RECON_BREAK_ASSIGNED`, `_PROPOSED`, `_APPROVED` and `_REJECTED`; the actor is `operator:<username>`.

A resolution books its correction through `LedgerService`, with source `RECON_BREAK` and `<breakId>:<code>`, as the
approver:

| Break | Resolution | Journal entry |
|---|---|---|
| `MISSING_IN_LEDGER` | `BOOKED_ADJUSTMENT` | `CAPTURE` at the processor's gross and fee (the order only if Ledgerline has it) |
| `FEE_MISMATCH` | `BOOKED_ADJUSTMENT` | `FEE_ADJUSTMENT` of actual − expected fee |
| `REFUND_NOT_BOOKED` | `BOOKED_ADJUSTMENT` | `REFUND` |
| `DISPUTE_NOT_BOOKED` | `BOOKED_ADJUSTMENT` | `DISPUTE` with the processor's dispute fee |
| `PAYOUT_REVERSAL_NOT_BOOKED` | `BOOKED_ADJUSTMENT` | `PAYOUT_REVERSAL` for the failed payout |
| `UNEXPECTED_BANK_DEBIT` | `BOOKED_ADJUSTMENT` | `BANK_FEE` |
| any with one ledger effect | `WRITE_OFF` | `WRITE_OFF` of that effect against 6900 |
| `AMBIGUOUS_MATCH` | `MATCHED_MANUALLY` (with `candidateRef`) | `BANK_DEPOSIT` from the picked bank line, and a `MANUAL` match |

* **Claims and ignored duplicates.** `PSP_ERROR_CLAIMED`, `BANK_ERROR_CLAIMED` and `DUPLICATE_IGNORED` book
  nothing. A claim keeps its ledger effect, as a reconciling item, until the money is recovered.
* **Sibling breaks.** A manual match takes the picked line out of the run's other open `AMBIGUOUS_MATCH` breaks. A
  sibling left with one candidate is told `MATCH_REMAINING_CANDIDATE`.
* **After a resolution.** The run's L3 is re-proved and its stats are recomputed.

**The second ADMIN.** Four eyes needs a second ADMIN account, the checker:

* `local`: `local-checker`.
* `test`: `test-checker`.
* `prod`: `LEDGERLINE_CHECKER_USERNAME` and `LEDGERLINE_CHECKER_PASSWORD_HASH`, both required.

### Ledger invariants


`GET /api/v1/ledger/invariants` evaluates this checklist (`domain.ledger.LedgerInvariants`) for one processor account
(default `mp_acct_live`); `GET /api/v1/ledger/trial-balance` and `GET /api/v1/ledger/entries` read the journal. All
three are public and read-only. Each result has a status of `PASS`, `FAIL` or `NOT_APPLICABLE`, the expected and
actual figures, and up to 20 offending entry or order ids.

| Code | Name | How it is checked |
|---|---|---|
| I1 | `ENTRY_BALANCED` | Each journal entry has at least 2 lines and its debits equal its credits. |
| I2 | `USD_POSITIVE_LINES` | Every journal line is in USD with an amount above zero. |
| I3 | `APPEND_ONLY_ENFORCED` | The append-only triggers on both journal tables and the deferred balance trigger are installed and enabled (`pg_trigger`). |
| I4 | `TRIAL_BALANCE_ZERO` | Total debits equal total credits across the whole journal. |
| I5 | `ONE_CAPTURE_PER_PAID_ORDER` | Each `PAID`, `PARTIALLY_REFUNDED` or `REFUNDED` order has exactly one unreversed capture, and its 4000 credit equals the order amount. |
| I6 | `REFUNDS_WITHIN_CAPTURE` | No order's unreversed refunds (4900 debits) exceed its captured revenue. |
| I7 | `PROCESSOR_RECEIVABLE_TIES` | Balance of 1100 plus open-break effects on 1100 equals MockPay's ending balance. Not applicable without a settlement file. |
| I8 | `IN_TRANSIT_TIES` | Balance of 1010 plus open-break effects on 1010 equals the PAID payouts without a bank deposit. Not applicable without a settlement file. |
| I9 | `CASH_TIES_TO_BANK` | Balance of 1000 plus open-break effects on 1000 equals the bank statement's closing ledger balance. Not applicable without a bank statement. |
| I10 | `SUSPENSE_NOT_AGED` | No item sits in 1900 Suspense beyond its SLA. |

I1 to I6 cover the whole journal; I7 to I9 and the balances are scoped to the processor account. I7 compares 1100
with the ending balance of the account's latest settlement file, and I8 compares 1010 with the sum of its `PAID`
payouts that no `BANK_DEPOSIT` entry names; both are `NOT_APPLICABLE` until a settlement file exists for the
account. I9 compares 1000 with the closing ledger balance of the latest statement that no correction has superseded,
and is `NOT_APPLICABLE` until one exists. I10 lists the account's `UNIDENTIFIED_RECEIPT` entries dated more than
`ledgerline.recon.suspense-max-age-business-days` (2) business days before that statement's as-of date, but only
while 1900 is not zero. Open-break effects are the summed `ledger_effects` of the account's open breaks and of
breaks resolved as a PSP or bank claim ([Reconciliation runs](#reconciliation-runs)).

### Reconciliation scenarios


`domain.recon.ReconScenario` lists 13 deterministic scenarios (ADR 0007, D12). `ScenarioDatasets` builds each one
from the same synthetic business day, and `application.ReconDatasetSeeder` seeds it directly rather than through
webhooks.

**The base day** has these parts:

* **Orders:** 40 orders, captured on D-1. Orders 39 and 40 are captured after MockPay's cutoff, so they are
  unsettled reconciling items.
* **Refund:** a 20.00 partial refund of order 1.
* **Payout:** one payout of everything else, effective at 00:00 UTC on D.
* **Bank:** one statement for D that credits that payout with its `PO-…` token and trace id.

**Seeding:**

* Orders are written through `OrderStore`.
* MockPay's record of each payment is written through `ProviderLedger` (recorded, then `SUCCEEDED`). The 5-minute
  status reconciliation therefore sees agreeing data.
* Journal entries are posted through `LedgerService` with `created_by` `recon:<slug>`, and these source types:
  * `RECON_SEED` for captures and refunds;
  * `OPENING_BALANCE` for the opening balance;
  * `PAYOUT_NOTIFICATION` for a payout booked from its notification.
* Ids come from SHA-256 of the account, a kind and a number (`DeterministicIds`), so a scenario gives the same
  dataset every time.

Each scenario changes its own order numbers. `bad-day` combines every change except `clean-day` and
`bank-file-resend`. The breaks below are the ones `ReconScenarioIT` asserts. Every scenario also ends with nothing
unexplained in I7 to I9 and no L3 break.

| Slug | What changes | Breaks after the first run |
|---|---|---|
| `clean-day` | Nothing. | None; 2 `CAPTURED_AFTER_CUTOFF` reconciling items. |
| `missed-refund` | MockPay refunds 20.00 on order 2; the ledger does not. | `REFUND_NOT_BOOKED` |
| `fee-drift` | MockPay charges 310 bps + 30 on orders 3 to 5; the ledger books 290. | 3 × `FEE_MISMATCH` |
| `unbooked-dispute` | MockPay settles a dispute (amount plus the 15.00 fee) on order 6. | `DISPUTE_NOT_BOOKED` |
| `amount-mismatch` | MockPay settles order 7 for 4.99 less. | `AMOUNT_MISMATCH` |
| `missing-items` | MockPay settles a charge the ledger never saw, and omits order 8. | `MISSING_IN_LEDGER`, `MISSING_AT_PROCESSOR` |
| `duplicate-settlement-line` | The file repeats order 9's balance transaction. | `DUPLICATE_SETTLEMENT_LINE`, `PAYOUT_NETTING_DIFFERENCE` |
| `holiday-in-transit` | Orders 10 to 14 are paid out at 23:30 UTC on D and arrive on bank day 2 (2026-12-28). | `PAYOUT_IN_TRANSIT`; `AUTO_CLEARED` after advancing a bank day. |
| `payout-failed` | Orders 15 to 17 are paid out, booked from the notification, then reversed by MockPay. | `PAYOUT_REVERSAL_NOT_BOOKED` |
| `unexpected-bank-items` | The bank adds a 250.00 ACH credit and a 35.00 service fee. | `UNEXPECTED_BANK_CREDIT`, `UNEXPECTED_BANK_DEBIT` |
| `ambiguous-payout` | Two payouts of the same amount arrive as two unreferenced MOCKPAY credits. | 2 × `AMBIGUOUS_MATCH`, 2 candidates each |
| `bank-file-resend` | Bank day 2 resends day 1 byte for byte; day 3 corrects it (group status 3). | None; day 2 is `RECON_FILE_DUPLICATE_IGNORED`, and day 3 supersedes the statement. |
| `bad-day` | Every change above except `clean-day` and `bank-file-resend`. | 16 breaks, one `IN_TRANSIT` |

Two behaviours are specific to bank re-runs:

* **Repeated lines.** A bank re-run treats a line that repeats one of the previous statement (same bank reference,
  type code, amount and value date) as already reconciled. A correction therefore re-reports the deposit without
  opening a new break.
* **After-cutoff captures.** A capture after the cutoff that MockPay lists as unsettled is matched by R1 and is also
  a `CAPTURED_AFTER_CUTOFF` reconciling item.

### Daily reconciliation report


`application.ReconReportService` builds the daily report of a run from the run, its breaks, its matches and the
ledger. `GET /api/v1/recon/runs/{id}/report` serves it:

* as JSON (the default);
* as Markdown (`Accept: text/markdown`), rendered by the pure `domain.recon.ReportMarkdown`;
* as CSV (`Accept: text/csv`), one row per break.

The report has these sections:

1. **Three-way proof.** 1100 against MockPay's ending balance, 1010 against the `PAID` payouts not yet at the bank,
   and 1000 against the bank's closing ledger balance. Each row shows the open-break effects that explain the
   difference. Unexplained = ledger + explained − outside, the same figure as the run's stats and I7 to I9.
2. **MockPay balance roll-forward.** Starting + activity − payouts = ending.
3. **Match results per layer.**
   * L1 counts the deduplicated settlement lines and its R1 matches.
   * L2 counts the `PAID` payouts and their R2 and R4 matches.
   * L3 counts the applicable balance invariants I7 to I10, and those that tie.
   * The auto-match rates are in basis points, rendered as percentages.
4. **Open breaks by type and age** (business days 0-1, 2-3, 4-7, 8-30, >30).
5. **Reconciling items.** Captures after the cutoff, payouts in transit, unidentified receipts in suspense, and
   outstanding claims.
6. **The ten largest open breaks.**
7. **Adjustments and write-offs** with their journal entries, proposers and approvers.
8. **Invariants I1 to I10.**
9. **Sign-off.**

Markdown money is US dollars with thousands separators. The output is deterministic and does not depend on the
locale.

**Sign-off** follows the ADR 0007, D10 rule that the preparer and reviewer differ:

* An ADMIN prepares the report of a `COMPLETED` run (`RECON_REPORT_PREPARED`).
* A different ADMIN reviews it (`RECON_REPORT_REVIEWED`, with the digest). Review renders the Markdown with the
  sign-off filled in and stores it in `recon_runs.report_markdown`, with its SHA-256 in `report_sha256`.
* From then on the Markdown is served verbatim, and every representation carries `X-Report-SHA256`.
* The hash covers the frozen text. The text names the preparer and reviewer but not its own hash.

**The golden test.** `ReconReportGoldenIT` pins the clock and the processor account, then:

1. runs `bad-day`;
2. delivers the next bank day;
3. writes off the `AMOUNT_MISMATCH` with four eyes;
4. signs the report;
5. compares the normalised Markdown with `src/test/resources/recon/golden/bad-day-report.md`.

With `-Dledgerline.recon.writeSamples=true` it refreshes that golden file instead, and writes these to
[`docs/samples/`](samples/):

* the normalised report, [`recon-report-bad-day.md`](samples/recon-report-bad-day.md);
* the raw MockPay settlement CSV and bank-day-1 BAI2 the run reconciled;
* the same statement as bank CSV.

### Reconciliation API


Public and rate limited. Starting a scenario and advancing a bank day share the 10 per minute scenario plan with the
chaos starts; everything else uses the public plan. Both `POST`s need `Idempotency-Key`. Amounts are cents.

| Method | Path | Purpose | Success |
|---|---|---|---|
| `GET` | `/api/v1/recon/scenarios` | The 13 scenarios: slug, title, description, what to watch for | `200` |
| `POST` | `/api/v1/recon/scenarios/{slug}?bankFormat=BAI2\|CSV` | Start a scenario on a fresh account `mp_acct_<8 hex>`; it runs in the background | `202` + `Location` |
| `GET` | `/api/v1/recon/runs` | The latest 20 runs with their stats | `200` |
| `GET` | `/api/v1/recon/runs/{id}` | One run: files, bank format and as-of date, bank days delivered and total, reconciling items, sign-off | `200` |
| `POST` | `/api/v1/recon/runs/{id}/advance-bank-day` | Deliver and reconcile the scenario's next bank statement (synchronous) | `202` + `Location` |
| `GET` | `/api/v1/recon/runs/{id}/breaks?status=&type=&layer=` | The run's breaks with business-day age, aging bucket (`0-1`, `2-3`, `4-7`, `8-30`, `>30`), SLA and best candidate score | `200` |
| `GET` | `/api/v1/recon/breaks/{id}` | One break with its ledger, processor and bank records, candidates, rules tried and events | `200` |
| `GET` | `/api/v1/recon/runs/{id}/files/settlement` | The itemized MockPay CSV as received (`text/csv`, `inline`) | `200` |
| `GET` | `/api/v1/recon/runs/{id}/files/bank` | The current statement as received (BAI2 `text/plain`, CSV `text/csv`, `inline`) | `200` |
| `GET` | `/api/v1/recon/runs/{id}/report` | The daily report by `Accept`: `application/json` (default), `text/markdown` or `text/csv`; `X-Report-SHA256` once reviewed | `200` |
| `POST` | `/api/v1/admin/recon/runs/{id}/prepare` | ADMIN: prepare the report of a `COMPLETED` run (needs `Idempotency-Key`) | `200` |
| `POST` | `/api/v1/admin/recon/runs/{id}/review` | ADMIN other than the preparer: review and freeze the report (needs `Idempotency-Key`) | `200` |

Problems:

| Problem | Status | When |
|---|---|---|
| `recon-unavailable` | `503` | The generators are off (`ledgerline.recon.enabled` is `false`, as in `prod` without `demo`). |
| `recon-scenario-not-found` | `404` | The slug is not a scenario. |
| `recon-run-not-found` | `404` | The run does not exist. |
| `recon-run-in-progress` | `409` | The run is still `RUNNING`, or another run of the account holds its lock. |
| `recon-break-not-found` | `404` | The break does not exist. |
| `recon-bank-day-unavailable` | `409` | The run has no further bank day, or it failed. |
| `recon-signoff-invalid` | `409` | The report cannot be prepared or reviewed now: the run is not `COMPLETED`, or it was already prepared or reviewed, or not prepared yet. |
| `recon-four-eyes-violation` | `409` | The approver proposed the resolution, or the reviewer prepared the report. |

A run that has no file yet answers `404` `not-found` on the file endpoints.

**Ledger (public, read-only).** `processorAccountId` defaults to `mp_acct_live`.

| Method | Path | Purpose | Success |
|---|---|---|---|
| `GET` | `/api/v1/ledger/entries?orderId=&paymentId=&processorAccountId=&limit=` | Journal entries with their lines, newest first; `limit` 1 to 200 | `200` |
| `GET` | `/api/v1/ledger/trial-balance?processorAccountId=` | Debits, credits and balance per account, with totals | `200` |
| `GET` | `/api/v1/ledger/invariants?processorAccountId=` | I1 to I10 with status, expected, actual, how checked and offending ids | `200` |

**Break actions (ADMIN, `Idempotency-Key`, body with the break's `version`).** Each answers `200` with the updated
break detail.

| Method | Path | Body | Effect |
|---|---|---|---|
| `POST` | `/api/v1/admin/recon/breaks/{id}/assign` | `ownerTeam`, optional `note` | `OPEN` → `INVESTIGATING` with that owner |
| `POST` | `/api/v1/admin/recon/breaks/{id}/propose` | `resolutionCode`, `note` (required), `candidateRef` for `MATCHED_MANUALLY` | Resolves, or waits in `PENDING_APPROVAL` |
| `POST` | `/api/v1/admin/recon/breaks/{id}/approve` | optional `note` | A different ADMIN applies the proposal |
| `POST` | `/api/v1/admin/recon/breaks/{id}/reject` | `note` (required) | Back to `INVESTIGATING` |



### Configuration

All synthetic demo values. Environment variables follow Spring's relaxed binding (`LEDGERLINE_RECON_ENABLED`).

| Key | Default | Meaning |
|---|---|---|
| `ledgerline.ledger.processor-account-id` | `mp_acct_live` | Processor account that live webhook postings belong to |
| `ledgerline.ledger.fee-bps` | `290` | MockPay expected fee rate, basis points |
| `ledgerline.ledger.fee-fixed-minor` | `30` | MockPay fixed fee per capture, cents |
| `ledgerline.recon.enabled` | `false` (`true` in `local` and `demo`) | The file generators, scenarios and recon API; off answers `503 recon-unavailable` |
| `ledgerline.recon.demo-business-date` | `2026-12-24` | The scenarios' business day D |
| `ledgerline.recon.processor-cutoff-utc` | `22:00` | MockPay's cutoff, on the day before D |
| `ledgerline.recon.bank-cutoff-utc` | `21:00` | The bank's cutoff |
| `ledgerline.recon.arrival-window-business-days` | `2` | How long a payout may take to reach the bank |
| `ledgerline.recon.holidays` | `2026-12-25`, `2027-01-01` | Non-business days besides weekends |
| `ledgerline.recon.bank-format` | `BAI2` | Default statement format (`BAI2` or `CSV`) |
| `ledgerline.recon.approval-threshold-minor` | `100000` | A proposal at or above this amount needs a second ADMIN |
| `ledgerline.recon.sev1-threshold-minor` | `1000000` | A break at or above this amount is SEV1 |
| `ledgerline.recon.suspense-max-age-business-days` | `2` | I10: longest an item may stay in suspense |
| `ledgerline.recon.dispute-fee-minor` | `1500` | MockPay's dispute fee |
| `ledgerline.recon.opening-balance-minor` | `1500000` | Each scenario account's opening bank balance |
| `ledgerline.recon.bank-account-ref` | `000123456789` | The synthetic bank account |

The checker account (the second ADMIN) is configured with the other accounts; see [Security](#security) and the
[runbook](runbook.md#reconciliation-operations).

### Known limits

* **USD only.** There is no FX scenario; a settlement file or statement in another currency is rejected.
* **BAI2 with one account per file.** A multi-account file is rejected (`MULTI_ACCOUNT_UNSUPPORTED`); there is no
  camt.053 parser.
* **No live daily job.** Reconciliation runs when a scenario starts or a bank day is advanced; nothing reconciles the
  live `mp_acct_live` webhook postings on a schedule.
* **Synthetic fee schedule.** The expected fee (290 bps + 30 cents, dispute fee 15.00) is a demo rule, not any
  processor's pricing, and the file formats are approximations of real exports.
* **Demo policy.** Break severities, owners, SLAs and resolution codes are SpecShield demo policy.

## Database schema

Flyway `V1__init.sql` to `V10__recon_break_proposal.sql` (PostgreSQL 17): `orders`, `order_events_inbox` (unique on
`provider, provider_event_id`; `order_id` for the timeline), `audit_log`, `idempotency_keys` (raw response bytes
for exact replay), `mockpay_ledger` (the simulator's own record), `outbox` (partial index on `next_attempt_at` where `status = 'PENDING'`; `claimed_at` set only while
`IN_FLIGHT`), `shedlock` (the lock that keeps the demo reset from running twice at once).
`V7__double_entry_ledger.sql` adds `ledger_accounts` (the seeded chart of accounts), `journal_entries` (unique on
`source_type, source_id`) and `journal_lines` (positive `amount_minor` with a side `D` or `C`). A deferred constraint
trigger rejects at commit any entry with fewer than 2 lines or unequal debits and credits, and triggers make both
journal tables append-only (`UPDATE` and `DELETE` raise; corrections are new `REVERSAL` entries). The demo reset
empties them with `TRUNCATE`, which fires no row triggers.
`V8__recon_sources.sql` adds the reconciliation source records, stored as received: `settlement_files` (MockPay's
itemized and balance CSVs, with the check starting + activity − payouts = ending), `settlement_payouts`,
`settlement_lines` (`balance_transaction_id` deliberately not unique, so duplicates can be detected),
`bank_statements` (BAI2 or CSV) and `bank_statement_lines`. Their date columns are UTC calendar dates (ADR 0007, D5).
The codecs that read and write these synthetic formats live in `domain.recon`; see [Reconciliation sources](#reconciliation-sources).
`V9__recon_runs.sql` adds `recon_runs` (status, the files reconciled, `stats` as `jsonb`, and the report sign-off columns), `recon_matches` (layer, rule, score and explanation), `recon_breaks` (type, severity, status, owner,
`ledger_effects`, SLA, candidates, rules tried, resolution and an optimistic `version`) and `recon_break_events`. `V10__recon_break_proposal.sql` adds
`recon_breaks.proposed_candidate_ref`, the bank line a `MATCHED_MANUALLY` proposal picks.
Check constraints mirror the domain invariants (amount range, `USD`, status list, refunded amount consistent
with status). Hibernate only validates the schema.
