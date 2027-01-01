# Changelog

All notable changes to Ledgerline are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to
[Semantic Versioning](https://semver.org/spec/v2.0.0.html). The public contract versioned here is the HTTP API in
[`docs/openapi.json`](docs/openapi.json) and the webhook and notification formats in [docs/reference.md](docs/reference.md).

## [Unreleased]

### Added

- ADR 0007: three-way reconciliation and double-entry ledger design.
- Double-entry journal schema (V7) with balance and append-only triggers, and pure posting rules.
- Journal entries are posted for captures and refunds in the same transaction as the order change.
- MockPay's payment webhooks (`POST /pay`) now include `data.paymentId`, the synthetic payment id booked on journal entries.
- Ledger invariants checklist and ledger read endpoints.
- Settlement and bank-statement source tables (V8) and synthetic MockPay CSV, BAI2 and bank CSV codecs with control-total validation.
- Gated MockPay settlement-file and synthetic bank-statement generators with idempotent, control-total-validated ingestion.
- Deterministic three-way matching engine (R1-R4) with typed breaks, ledger effects and persisted runs (V9).
- Thirteen deterministic three-way reconciliation scenarios and the public /api/v1/recon API.
- Break lifecycle with maker-checker approval, resolution postings and an append-only break event trail.
- Daily reconciliation report (JSON, Markdown, CSV) with three-way proof, aging, adjustments and hashed preparer/reviewer sign-off.
- Reconciliation console page with dashboard, KPIs, source files and break queue.
- Break detail with evidence and rule trace, maker-checker resolution UI, invariants checklist and signable report view.
- Reconciliation smoke test (`scripts/recon-smoke.sh`) run by the scheduled synthetic check, and a profile test that only the demo profile enables reconciliation in production.
- H3, DNS, monitoring, alerts and cost caps (`docs/dns-monitoring-alerts.md`):
  - `infra/dns`: the Cloudflare zone as Terraform. It covers `www` on Pages, the proxied apex record (the redirect rule
    stays in the dashboard), the `*.labs` hosts (DNS only), the ACM validation record, `status` (once the status page
    exists), CAA, SPF, DKIM and DMARC (`p=none` with reports; quarantine after 14 days). Existing records are adopted
    with import blocks.
  - `infra/monitoring`: Better Stack as Terraform. It covers monitors for the website, the Ledgerline and AgentGate
    health and the MCP endpoint (expects 401), e-mail alerts (phone-app push and certificate-expiry alerts with
    `paid_plan`, which the free plan rejects), and the status page.
  - Sentry in the API and the console, off unless a DSN is set:
    - environment tag, and release = git SHA;
    - no personal data, checked by `SentryIT`;
    - the console's DSN comes from `GET /api/v1/meta`, which gains a `sentry` field, and the CSP allows its host.
  - HOST-T05: `synthetic.yml` runs LL-E01 against production every 30 minutes, opens an issue on failure and closes it
    on recovery.
  - `scripts/aws/cost-review.sh` and a monthly review reminder, `docs/ops/monthly-review.ics`.
- Production stack for a single server, `docker-compose.prod.yml`: Caddy with automatic HTTPS in front of the app,
  PostgreSQL 17 on an internal network, a daily `pg_dump` with retention, read-only root filesystem, dropped
  capabilities and log rotation. Configuration template in `deploy/prod.env.example`; procedures in the runbook.
- CI job `container` (HOST-T01..T03, `scripts/container-check.sh`): the production image under that compose file is
  healthy within 60 s, runs as UID 10001 with a read-only root filesystem, and is under 300 MB compressed.
- AWS deployment as code in `infra/` (Terraform, `us-east-1`): VPC without a NAT gateway, ECS Fargate behind an
  Application Load Balancer with an ACM certificate, RDS PostgreSQL 17 with one database and login role per app, ECR,
  configuration in SSM Parameter Store (random secrets written write-only, never in state), least-privilege IAM, a
  GitHub OIDC deploy role limited to main, AWS Budgets and Cost Anomaly Detection. Modules are reusable for more apps.
- `.github/workflows/deploy.yml`: after CI passes on main, build and push the image (tag = git SHA), roll it out on ECS,
  smoke-test the public URL (HOST-T04) and redeploy the previous task definition on failure. Skipped until the AWS
  repository variables exist.
- CI job `infra` (HOST-T06, HOST-T07): `terraform fmt`, `validate`, `tflint` and a Trivy config scan with no HIGH or
  CRITICAL findings.
- `demo` Spring profile, used with `prod` for the hosted demo: enables the payment simulator and the built-in demo
  merchant with the production secrets, so the chaos scenarios run end to end. `docker-compose.prod.yml` uses
  `prod,demo` by default.

### Changed

- Document the ledger and three-way reconciliation, the runbook and the demo script.
- The image ships a JVM AOT cache recorded at build time, which roughly halves startup (6.3 s to 3.3 s at 1 vCPU,
  76 s to 39 s at 0.25 vCPU, measured locally; see the runbook). The jar is now extracted as `app.jar` plus `lib/`
  and started with `java -jar`, and the image carries the OCI `revision` and `version` labels.
- The `prod` profile caps the database pool at 10 connections with a 5 s connection timeout, and the image declares
  `/tmp` as a volume so platforms that mount an empty volume there (ECS Fargate) keep it writable.
- README limitations: the CodeQL alert is fixed, so the evidence file reports `codeql: pass`.

### Fixed

- Deploys now copy the newest task definition in the family, not the one the service runs. Before, a Terraform change
  to the environment or secrets never reached the running app.
- AWS database bootstrap: the app role is created with `LOGIN` and a password only, because RDS's master user cannot set
  `SUPERUSER` or `REPLICATION` attributes (the first run failed with "permission denied to alter role").
- AWS deploy role: it trusted the old OIDC subject format (`repo:owner/name`), but this repository issues immutable
  subject claims (`repo:owner@<id>/name@<id>`), so the first deploy could not assume the role. The subject prefix is now a
  variable (`github_oidc_subject_prefix`) set to the repository's immutable form.
- Deploy workflow, first deploy: it waited for the whole service to be stable, which the failing placeholder deployment
  (Terraform's `initial` image tag, never pushed) prevented, and then "rolled back" to that placeholder. It now waits for
  its own deployment (up to 20 minutes) and rolls back only to a revision whose image exists in ECR.
- Deploy workflow: the image build is retried up to 3 times, because Maven Central can rate-limit shared runners (HTTP 429).
- AWS deploy role: added `ecr:DescribeRepositories`, which the Deploy workflow uses to look up the repository URI.
- Terraform no longer shows a change to the RDS parameter group on every plan (`rds.force_ssl` is applied on reboot).
- Builds no longer fail on Maven Central rate limits (HTTP 429), which failed CI and deploy builds several times on
  GitHub's shared runners: CI workflows and the Docker build fetch Maven and dependencies through Google's public mirror
  of Central (`.mvn/central-mirror-settings.xml`, `MVNW_REPOURL`; the Maven download is still checked against
  `distributionSha256Sum`). `./mvnw` on a developer machine still uses Central. Maven also retries downloads 6 times, 10 s apart and
  growing (`.mvn/maven.config`, was 3 times from 5 s). The Deploy workflow's own build retry is removed.

### Security

- The webhook signature verifier feeds the timestamp prefix and the raw body to the HMAC separately instead of
  concatenating them into a buffer sized from the request, so no array length is computed from user input
  (CodeQL `java/tainted-arithmetic`, alert #11). Signatures and behaviour are unchanged.
- Request methods and URIs are sanitised before they are logged (non-printable characters replaced, length
  capped at 512), so a crafted request cannot forge log lines in the plain-text log format (CodeQL
  `java/log-injection`, alerts #9 and #10).

## [1.0.0] - 2026-11-24

First tagged release of the SpecShield Labs internal demonstration. Synthetic data only; not a production payment
system.

### Added

- Order domain with a payment state machine, money as `long` minor units in USD, UTC `Instant`s, and the
  PostgreSQL 17 schema as Flyway migrations (#4).
- Public orders REST API (`/api/v1/orders`) with Stripe-style `Idempotency-Key` handling: request fingerprinting,
  byte-exact replay, `409` while in progress, `422` on key reuse; RFC 9457 problem+json for every error (#5).
- MockPay payment-provider simulator sending real HMAC-signed webhooks, and a hardened receiver: raw-byte
  verification, constant-time comparison, 300 s tolerance, PostgreSQL inbox deduplication, sequence-ordered event
  application, orphan reprocessing and reconciliation (#6).
- Transactional outbox with a `FOR UPDATE SKIP LOCKED` relay, signed merchant notifications, full-jitter backoff,
  dead letters, admin replay and a crash watchdog (#7).
- Public chaos API with eight failure scenarios, HTTP Basic admin roles (`VIEWER`, `ADMIN`) with BCrypt hashes,
  per-IP rate limiting with a trusted-proxy rule, and a nightly demo data reset under ShedLock (#8).
- React operations console with live order timelines, outbox view, metrics strip and Playwright end-to-end tests
  including axe accessibility checks (#9).
- Engineering evidence: OpenTelemetry tracing and ECS JSON logs, JaCoCo and PIT gates, k6 load test, OWASP ZAP,
  Trivy, CodeQL and OpenSSF Scorecard, and `evidence/latest.json` published to GitHub Pages by CI (#15).
- Documentation for engineering leaders: a rewritten README (guarantees mapped to test IDs, architecture and
  duplicate-delivery diagrams, failure scenarios, limitations, scaling plan, code tour), a recorded console tour,
  [docs/reference.md](docs/reference.md), [docs/runbook.md](docs/runbook.md), [CONTRIBUTING.md](CONTRIBUTING.md) and
  this changelog.
- Architecture decision records 0001, 0004, 0005 and 0006 in MADR format; 0002 and 0003 restructured to MADR.
- CI: `fresh-clone` job (LL-N06) that starts the stack from a clean checkout and must be healthy within 180 s, and a
  lychee link check over all Markdown.
- Release workflow: pushing a `v*` tag creates the GitHub release with its CHANGELOG section and attaches the
  CycloneDX SBOM (`bom.json`).

### Known limitations

- See [README, section 7](README.md#7-security-notes-and-known-limitations): in-memory per-instance rate limits,
  single region, HTTP Basic admin, MockPay is a simulator, and one open high-severity CodeQL alert awaiting triage.

[Unreleased]: https://github.com/specshield-io/ledgerline/compare/v1.0.0...HEAD
[1.0.0]: https://github.com/specshield-io/ledgerline/releases/tag/v1.0.0
