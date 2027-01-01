# Ledgerline runbook

Operational procedures for Ledgerline, a SpecShield Labs internal demonstration with **synthetic data only**. It
is not a production payment system; these procedures show how we would run it, and they work against the stack
in this repository.

Contents: [Deploy](#deploy) · [AWS](#aws-ecs-fargate-rds-terraform) · [Reset the demo data](#reset-the-demo-data) ·
[Rotate a webhook secret with zero downtime](#rotate-a-webhook-secret-with-zero-downtime) ·
[Read the metrics](#read-the-metrics) · [Common incidents](#common-incidents)

## Deploy

The service is one container image (API and console) plus PostgreSQL 17. The steps below apply to any container
platform; for a single server, the repository includes a ready stack ([Single server](#single-server-docker-composeprodyml)).
For AWS, `infra/` holds the Terraform and `.github/workflows/deploy.yml` the pipeline
([AWS](#aws-ecs-fargate-rds-terraform)).

### 1. Build the image

```bash
docker build --build-arg GIT_SHA=$(git rev-parse --short HEAD) --build-arg APP_VERSION=1.0.0 \
  -t ledgerline-api:$(git rev-parse --short HEAD) .
```

The build runs `./mvnw package` inside the image (tests run in CI, not in the image build). CI scans the same
image with Trivy and fails on any CRITICAL vulnerability (LL-N05), and runs it under the production compose file
(HOST-T01..T03: healthy within 60 s, UID 10001, read-only root filesystem, under 300 MB compressed).

What the image does for production:

- Runs as UID 10001 and needs only `/tmp` writable: run it with a read-only root filesystem and a tmpfs on `/tmp`.
- Has no `HEALTHCHECK`; the platform checks `GET /actuator/health` (compose healthcheck, load balancer target group).
- Carries the OCI labels `org.opencontainers.image.revision` (`GIT_SHA`) and `.version` (`APP_VERSION`).
- Ships a **JVM AOT cache** (Java 25, the successor of CDS), recorded by a training start during the build, which
  roughly halves startup. Measured with `docker run --cpus` on an Apple silicon laptop (Colima), time to Spring's
  "Started" line, mean of 2 to 3 runs:

  | CPU limit | Without the cache | With the cache |
  |---|---|---|
  | 1 vCPU | 6.3 s | 3.3 s |
  | 0.25 vCPU | 76 s | 39 s |

  Startup is CPU-bound: on a 0.25 vCPU task allow a health-check grace period of at least 90 s, or use 0.5 vCPU.
  The cache is 139 MB on disk and about 33 MB compressed. The whole image is about 211 MB (arm64) to 231 MB (amd64)
  compressed, which is what a registry stores and a host pulls, and 546 MB uncompressed on a GitHub runner (amd64).

### 2. Configure the `prod` profile

Every value below is required unless marked optional; with one missing, startup fails instead of running with a
default.

| Variable | Meaning |
|---|---|
| `SPRING_PROFILES_ACTIVE=prod` | JSON (ECS) logs, Swagger UI off, no built-in secrets or accounts. The hosted demo runs `prod,demo`: the `demo` profile adds the payment simulator (signing with `LEDGERLINE_MOCKPAY_WEBHOOK_SECRETS`) and the built-in demo merchant (verifying with `LEDGERLINE_MERCHANT_SIGNING_SECRETS`), so the chaos scenarios work |
| `LEDGERLINE_DB_URL`, `LEDGERLINE_DB_USER`, `LEDGERLINE_DB_PASSWORD` | PostgreSQL 17 (JDBC URL) |
| `LEDGERLINE_MOCKPAY_WEBHOOK_SECRETS` | Webhook receiver secrets, comma separated, at least 32 characters each |
| `LEDGERLINE_MERCHANT_URL` | Where merchant notifications are POSTed |
| `LEDGERLINE_MERCHANT_SIGNING_SECRETS` | Secrets that sign merchant notifications, comma separated |
| `LEDGERLINE_ADMIN_USERNAME`, `LEDGERLINE_ADMIN_PASSWORD_HASH` | ADMIN account; BCrypt hash, never a password |
| `LEDGERLINE_CHECKER_USERNAME`, `LEDGERLINE_CHECKER_PASSWORD_HASH` | Second ADMIN account, the checker who approves another admin's break resolution (four eyes); BCrypt hash; required |
| `LEDGERLINE_VIEWER_USERNAME`, `LEDGERLINE_VIEWER_PASSWORD_HASH` | Optional VIEWER account |
| `LEDGERLINE_TRUSTED_PROXIES` | Optional CIDRs of the proxies in front of the app; unset, `X-Forwarded-For` is ignored |
| `OTEL_EXPORTER_OTLP_ENDPOINT`, `OTEL_EXPORTER_OTLP_HEADERS` | Optional OTLP/HTTP export of traces and metrics |

Make a hash with `htpasswd -nbBC 12 "" 'the-password' | cut -d: -f2`. Keep secrets in the platform's secret store,
never in the repository or the image.

### 3. Roll out

1. **Migrations run at startup** (Flyway, forward-only, `V<n>__*.sql`). Every migration must work with the
   previous application version still running, because during a rolling deploy both versions share the database.
   Hibernate only validates the schema; a mismatch fails startup, before traffic.
2. **Start new instances** and wait for `GET /actuator/health` to return `{"status":"UP"}` (it includes the
   database).
3. **Stop old instances** with SIGTERM. Shutdown is graceful (`server.shutdown: graceful`, 20 s per phase); give
   the platform at least 30 s before SIGKILL (as `docker-compose.yml` does).
4. **What a deploy can interrupt, and why it is safe:**
   - An outbox delivery in flight when an instance dies stays `IN_FLIGHT`; the watchdog returns it to `PENDING`
     after 60 s and it is delivered again. Merchants deduplicate by `Ledgerline-Event-Id`
     ([ADR 0003](adr/0003-transactional-outbox.md)).
   - A webhook interrupted before commit rolls back completely; the provider retries and it is processed as new.
   - A request interrupted between its business commit and storing its idempotent response leaves the key
     `IN_PROGRESS` (409) until it expires after 24 h ([ADR 0005](adr/0005-idempotency-key-design.md)).
5. **Verify**: `GET /api/v1/meta` reports the new `gitSha`; `ledgerline_outbox_pending` drains; no rise in
   `ledgerline_webhook_failures_total`.

**Rollback**: deploy the previous image. Because migrations are forward-only and backward compatible, the previous
version runs on the newer schema. Never edit or delete an applied migration.

**More than one instance**: safe for the outbox relay (`SKIP LOCKED`, [ADR 0004](adr/0004-postgres-skip-locked-over-a-broker.md))
and the nightly reset (ShedLock). Rate limits are per instance, so the effective limit is N times higher.

### Single server (`docker-compose.prod.yml`)

One server with Docker runs the whole stack: Caddy (automatic HTTPS from Let's Encrypt, HTTP/3) in front of the app,
PostgreSQL 17 on an internal network, and a backup container. Only ports 80 and 443 are published.

```bash
cp deploy/prod.env.example .env.prod        # fill in every value (git-ignored)
GIT_SHA=$(git rev-parse --short HEAD) docker compose --env-file .env.prod -f docker-compose.prod.yml up -d --build --wait
docker compose --env-file .env.prod -f docker-compose.prod.yml logs -f app
```

- **Before the first start**, point `LEDGERLINE_DOMAIN`'s DNS at the server and open ports 80 and 443; Caddy needs
  both to obtain the certificate.
- **Hardening** in the compose file: read-only root filesystem with a 128 MB tmpfs on `/tmp`, all Linux capabilities
  dropped, `no-new-privileges`, 1 GB memory limit, log rotation (5 files of 10 MB per container), restart
  `unless-stopped`. The app trusts `X-Forwarded-For` only from Caddy's fixed address.
- **Upgrades** restart the app container, so a single server has a short outage (the app starts in seconds; webhook
  senders retry). For zero-downtime deploys use a platform that runs old and new side by side, as in
  [Roll out](#3-roll-out).
- **Backups**: the `backup` container writes a `pg_dump` (custom format) at start and every 24 h to the `pgbackups`
  volume and deletes dumps older than `LEDGERLINE_BACKUP_KEEP_DAYS` (default 7). Copy them off the server as well,
  for example with a nightly `rsync` or an object-storage upload: a backup on the same disk does not survive losing
  the disk. Restore:

  ```bash
  c="docker compose --env-file .env.prod -f docker-compose.prod.yml"
  $c exec backup ls -l /backups                                  # pick a dump
  $c stop app
  $c exec backup sh -c 'PGPASSWORD="$POSTGRES_PASSWORD" pg_restore --clean --if-exists \
    -h postgres -U "$POSTGRES_USER" -d "$POSTGRES_DB" /backups/<file>.dump'
  $c start app
  ```

`scripts/container-check.sh` runs this stack (without Caddy) with throwaway secrets, as CI does.

### AWS (ECS Fargate, RDS, Terraform)

`infra/` deploys Ledgerline to `us-east-1`. One internet-facing Application Load Balancer (certificate for
`*.labs.<domain>`) routes `ledgerline.labs.<domain>` to an ECS Fargate service (one task, 0.25 vCPU, 1 GB, x86_64, read-only
root filesystem, public IP, reachable only from the load balancer). One RDS PostgreSQL 17 instance (`db.t4g.micro`, private
subnets, TLS required, 7-day backups) holds one database per app. There is no NAT gateway. Configuration comes from SSM
Parameter Store: Terraform generates the random secrets write-only (never in state), and you create the ADMIN and checker password hashes.
AgentGate (H4) reuses the network, cluster, load balancer and database with two more `module "service"` blocks.

| Path | What |
|---|---|
| `infra/bootstrap/` | S3 bucket for Terraform state (versioned, encrypted, TLS only), applied once with local state |
| `infra/envs/prod/` | The environment: modules wired together, GitHub OIDC provider, AWS Budgets and Cost Anomaly Detection |
| `infra/modules/network`, `database`, `cluster`, `service` | VPC; RDS; ECS cluster + load balancer + certificate + security groups; one app |
| `scripts/aws/db-bootstrap.sh` | Runs the one-off task that creates the app's login role and database (the database has no public endpoint) |
| `.github/workflows/deploy.yml` | Build, push, deploy, smoke test, roll back on failure |

Needs Terraform 1.11 or newer (CI uses 1.17.3), AWS CLI v2 and jq, and credentials for the account (`aws login` or SSO).

#### First deployment

1. **State bucket** (once per account):
   ```bash
   cd infra/bootstrap && terraform init && terraform apply -var state_bucket_name=specshield-terraform-state-<account id>
   ```
2. **Inputs**: in `infra/envs/prod`, copy `backend.hcl.example` to `backend.hcl` and `terraform.tfvars.example` to
   `terraform.tfvars` (both git-ignored), fill in the bucket, `domain` and `alert_email`. For a fork, also set
   `github_oidc_subject_prefix` to what `gh api repos/<owner>/<name>/actions/oidc/customization/sub` shows
   (`sub_claim_prefix` when `use_immutable_subject` is true, otherwise `repo:<owner>/<name>`).
3. **Certificate first** (the apply waits for DNS validation):
   ```bash
   terraform init -backend-config=backend.hcl
   terraform apply -target=module.cluster.aws_acm_certificate.this
   terraform state show module.cluster.aws_acm_certificate.this | grep resource_record_
   ```
   In Cloudflare, create that CNAME (`resource_record_name` to `resource_record_value`), **DNS only** (grey cloud).
4. **Everything else**: `terraform plan -out=prod.tfplan`, review, `terraform apply prod.tfplan`. Then create the
   `ledgerline.labs.<domain>` CNAME to the load balancer from `terraform output dns_records`, DNS only. Proxying through
   Cloudflare would make every client appear as a Cloudflare address to the rate limiter.
5. **ADMIN and checker password hashes** (the only secrets you set by hand; single quotes keep the `$` signs). Use a
   different password for each: the checker approves what the admin proposes.
   ```bash
   hash=$(docker run --rm caddy:2-alpine caddy hash-password --plaintext 'the-password')
   aws ssm put-parameter --name /ledgerline/prod/admin-password-hash --type SecureString --value "$hash"
   hash=$(docker run --rm caddy:2-alpine caddy hash-password --plaintext 'another-password')
   aws ssm put-parameter --name /ledgerline/prod/checker-password-hash --type SecureString --value "$hash"
   ```
6. **Database role**: `scripts/aws/db-bootstrap.sh` (creates `ledgerline_app` and database `ledgerline`; idempotent).
7. **Pipeline**: copy `terraform output github_actions_variables` into the repository's Actions variables (not
   secrets: none of them is secret). Then run the Deploy workflow by hand once (Actions, Deploy, Run workflow on main).
   Until then the service has no image to run and its events show pull errors for the `initial` tag; that is expected,
   and that first deploy does not roll back to it on failure.

#### Everyday operations

- **Plan and apply**: `cd infra/envs/prod && terraform plan -out=prod.tfplan && terraform apply prod.tfplan`. The ECS service
  ignores task definition changes, so an apply never rolls back a deploy. A Terraform change to the task definition
  (environment, secrets, size) registers a new revision; the next deploy copies the newest revision in the family and
  only swaps the image, so it carries the change. To apply it now, run the Deploy workflow by hand (Actions, Deploy,
  Run workflow): it reuses the image already pushed for main. (`--force-new-deployment` restarts the revision the
  service runs, without the Terraform change; use it to re-read secrets.)
- **Deploy**: merging to main. When CI passes, `deploy.yml` builds the image (tag = git SHA, immutable), registers a
  task definition with only the image changed, updates the service (rolling: a new task must pass the load balancer
  health check before the old one stops; ECS's circuit breaker rolls a failing deployment back), checks that the new
  task definition is the one running, and runs HOST-T04 against the public URL: `/api/v1/meta` reports this commit and
  a happy-path payment ends `PAID` within 10 s. If any step fails, it redeploys the previous task definition.
- **Rollback by hand**: list recent revisions and point the service at one; it rolls like a deploy.
  ```bash
  aws ecs list-task-definitions --family-prefix ledgerline --sort DESC --max-items 5
  aws ecs update-service --cluster specshield-labs --service ledgerline --task-definition ledgerline:<revision>
  aws ecs wait services-stable --cluster specshield-labs --services ledgerline
  ```
- **Logs**: `aws logs tail /ecs/ledgerline --follow --since 30m` (JSON lines; filter with
  `--filter-pattern '{ $.log.level = "ERROR" }'`). Deployment problems: `aws ecs describe-services --cluster
  specshield-labs --services ledgerline --query 'services[0].events[:10]'`.
- **Scale**: set `ledgerline_desired_count` in `terraform.tfvars` and apply (the outbox relay and the nightly reset are
  safe with several tasks; rate limits are per task). More CPU: `cpu` in the module call. At 0.25 vCPU the app starts
  in about 40 s; the health check grace period is 90 s.

#### Rotate secrets on AWS

ECS reads secrets when a task starts, and a deploy starts new tasks before stopping old ones. So a rotation is "change
the parameter, force a new deployment", and the two-secret support of the webhook and notification signatures keeps it
free of failed deliveries:

```bash
p=/ledgerline/prod/mockpay-webhook-secrets              # or merchant-signing-secrets
old=$(aws ssm get-parameter --name $p --with-decryption --query Parameter.Value --output text)
new=$(openssl rand -hex 32)
aws ssm put-parameter --name $p --type SecureString --overwrite --value "${old},${new}"   # 1. both
aws ecs update-service --cluster specshield-labs --service ledgerline --force-new-deployment
aws ecs wait services-stable --cluster specshield-labs --services ledgerline
aws ssm put-parameter --name $p --type SecureString --overwrite --value "${new}"          # 2. new only
aws ecs update-service --cluster specshield-labs --service ledgerline --force-new-deployment
```

In the hosted demo, MockPay signs with the same parameter the receiver verifies, so step 1 makes every delivery carry
both signatures and step 2 removes the old one. The ADMIN hash: put the new value, force a new deployment. The
database password is the exception: `ledgerline_app` has one password, so put a new value in
`/ledgerline/prod/db-password`, run `scripts/aws/db-bootstrap.sh` (sets it on the role) and force a new deployment
right away. Connections already open keep working; new connections from old tasks fail until the new task is up, so
expect a short window of errors.

#### Estimated monthly cost

List prices for `us-east-1` as of this writing, on-demand, before credits; check them in the
[AWS Pricing Calculator](https://calculator.aws/) before relying on them. Traffic is assumed small (a demo).

| Component | Basis | Per month |
|---|---|---|
| Fargate task (Ledgerline) | 0.25 vCPU + 1 GB, x86_64, always on | ~$11 |
| Application Load Balancer | hourly charge plus a few LCUs; shared by every app | ~$18–22 |
| RDS PostgreSQL `db.t4g.micro` | single-AZ instance + 20 GB gp3; backups up to the database size are free | ~$14 |
| Public IPv4 addresses | load balancer (2) + task (1), $0.005 per hour each | ~$11 |
| CloudWatch Logs, ECR, Secrets Manager | small log volume, about 5 GB of images, 1 secret (RDS master) | ~$2–3 |
| SSM Parameter Store | standard parameters | $0 |
| **Total for Ledgerline** | | **~$56–61** |

AgentGate adds two tasks and their public IPs (about $15 each) to the same load balancer and database.

#### DNS, monitoring, alerts and the monthly review

[dns-monitoring-alerts.md](dns-monitoring-alerts.md) is the H3 checklist, with most of it as code:
- **DNS:** `infra/dns`, the Cloudflare records, CAA, SPF/DKIM/DMARC and the apex redirect.
- **Uptime monitoring:** `infra/monitoring`, the Better Stack monitors, alerts and status page.
- **Error reporting:** Sentry.
- **Synthetic check:** the HOST-T05 journey every 30 minutes.
- **Cost guardrails:** first weekday of each month, run `scripts/aws/cost-review.sh` and go through the checklist in
  `docs/ops/monthly-review.ics` (import it into your calendar).

### Local stack

```bash
docker compose up --build --wait     # PostgreSQL 17 + app on http://localhost:8080
docker compose down                  # stop, keep data
docker compose down -v               # stop and delete the database volume
```

## Reset the demo data

The demo data is 25 synthetic orders (`demo-1001` to `demo-1025`) across every status.

- **Automatically**: every night at 03:00 UTC (`demo.DemoReset`), under the ShedLock lock `demo-data`, so with
  several instances it runs once.
- **On demand** (ADMIN):

  ```bash
  curl -s -X POST -u "$ADMIN_USER:$ADMIN_PASSWORD" -H "Idempotency-Key: reset-$(uuidgen)" \
    https://<host>/api/v1/admin/reset
  # {"reset":true,"seededOrders":25}
  ```

  `409` means a reset is already running elsewhere (the lock is held); wait and retry. Locally the account is
  `local-admin` / `local-dev-only-admin-password` (synthetic, in `application.yml`).
- **From scratch, locally**: `docker compose down -v && docker compose up --build --wait`; an empty database is
  seeded at startup.

A reset deletes every order and its inbox, audit and outbox rows, then reseeds. It does not reset the in-memory
metric counters (`/api/v1/stats` counts since the instance started).

## Reconciliation operations

Three-way reconciliation ([reference](reference.md#ledger-and-reconciliation)) runs on demand: a scenario start or
**Advance bank day** in the console, or the matching `POST`s under `/api/v1/recon`. All data is synthetic.

### Smoke test after a deploy

```bash
scripts/recon-smoke.sh https://<host>
```

The script:

1. checks health;
2. checks that the 13 scenarios are listed;
3. starts one `clean-day` run (its only `POST`);
4. waits up to 60 s for `COMPLETED`;
5. checks that there are no open breaks, no unexplained cash and no failed invariant;
6. checks that the Markdown report says "Synthetic demo data".

It exits non-zero and names the failed check. A `404` or `503` on the scenarios means the `demo` profile (and with it
`ledgerline.recon.enabled`) is not active. The synthetic-check workflow runs the same script every 30 minutes
against `LEDGERLINE_PUBLIC_URL`, next to LL-E01.

### A run stays `RUNNING`

Runs of one processor account are serialised by the ShedLock lock `recon-run-<account>`, held for at most 2 minutes
(`lockAtMostFor`). A run normally finishes in seconds; a run that is still `RUNNING` means its work is executing or
the instance died while holding the lock.

1. Look at the lock (read only):

   ```sql
   SELECT name, lock_until, locked_at, locked_by FROM shedlock WHERE name LIKE 'recon-run-%';
   ```

2. If `lock_until` is in the future, wait until it passes. A new run of that account is refused meanwhile with
   `409 recon-run-in-progress`.
3. After `lock_until`, start the scenario again or advance the bank day; the next run takes the lock. A run that
   failed has a `RECON_RUN_FAILED` audit row and a `failureDetail` (`GET /api/v1/recon/runs/{id}`).

**Never delete rows from or truncate `shedlock`.** The same table holds the demo-reset lock `demo-data`; removing a
row lets two instances run the same job at once.

### An ingest is rejected

A settlement file or statement that does not parse or add up is rejected, nothing is stored, and the run ends
`FAILED` with the reason in `failureDetail`. BAI2 reasons (`Bai2ValidationException.Reason`), with the 1-based record:

| Reason | Meaning |
|---|---|
| `CONTROL_TOTAL_MISMATCH_49` / `_98` / `_99` | The account, group or file trailer's control total is not the sum of the 03 and 16 amounts |
| `RECORD_COUNT_MISMATCH_49` / `_98` / `_99` | The trailer's record count is wrong |
| `SUMMARY_MISMATCH_100` / `_400` | The 03 total credits or debits (or their counts) do not match the 16 records |
| `BALANCE_IDENTITY_FAILED` | Opening + credits − debits is not the closing ledger balance |
| `MULTI_ACCOUNT_UNSUPPORTED` | More than one account or group; the demo reads one |
| `UNKNOWN_RECORD`, `MALFORMED_RECORD` | A record type outside 01, 02, 03, 16, 88, 49, 98, 99, or a field that does not parse (including a currency other than USD) |

A MockPay file is rejected when its header is not the documented one, a currency is not `usd`, or the balance summary
does not satisfy starting + activity − payouts = ending. The sender fixes the file; nothing needs cleaning up here.

### A duplicate file

A file whose SHA-256 was already ingested is not stored again: the audit log gets `RECON_FILE_DUPLICATE_IGNORED`, and
**Advance bank day** answers with outcome `DUPLICATE` (the `bank-file-resend` scenario shows it). No action is needed.
A BAI2 correction (group status 3) is a different file: it supersedes the statement for that account and day.

### The nightly reset

The demo reset ([above](#reset-the-demo-data)) also empties the journal and every reconciliation table
(`settlement_*`, `bank_statement*`, `recon_runs`, `recon_matches`, `recon_breaks`, `recon_break_events`) with the same
`TRUNCATE`. Runs, breaks and signed reports do not survive 03:00 UTC. `shedlock` is not touched.

### Checker credentials in prod

Four-eyes approval and report review need a second ADMIN, the checker. In `prod` both variables are required, and
startup fails without them:

* `LEDGERLINE_CHECKER_USERNAME`
* `LEDGERLINE_CHECKER_PASSWORD_HASH` (BCrypt)

On AWS the hash comes from the SSM SecureString `/ledgerline/prod/checker-password-hash`, created by the operator
before `terraform apply` (see [First deployment](#first-deployment)). Rotate it like the admin hash: store a new
hash, then roll out a new task.

## Rotate a webhook secret with zero downtime

Both directions accept and produce **several secrets at once**, so a secret can be replaced without a single valid
delivery failing. Secrets are read at startup: each step below is a configuration change followed by a rolling
restart. With one instance a restart is a short outage; deliveries during it are retried by the sender and still
verify, because no step removes a secret that is still in use.

### Inbound: provider to Ledgerline (`LEDGERLINE_MOCKPAY_WEBHOOK_SECRETS`)

The receiver accepts a delivery when **any** `v1` in `MockPay-Signature` matches **any** configured secret
(LL-U12).

1. **Add** the new secret next to the old one: `LEDGERLINE_MOCKPAY_WEBHOOK_SECRETS=<old>,<new>`. Roll out.
2. **Switch the provider** to sign with the new secret (in the provider's dashboard; for MockPay,
   `ledgerline.mockpay.signing-secrets`, which signs with every listed secret, one `v1` each).
3. **Wait** longer than the provider's retry horizon, so no retry signed with the old secret is still pending.
   Check `ledgerline_webhook_rejected_total{reason}` stays flat.
4. **Remove** the old secret: `LEDGERLINE_MOCKPAY_WEBHOOK_SECRETS=<new>`. Roll out.

### Outbound: Ledgerline to merchants (`LEDGERLINE_MERCHANT_SIGNING_SECRETS`)

Ledgerline signs each notification with **every** configured secret, one `v1` per secret in
`Ledgerline-Signature`.

1. **Add** the new secret: `LEDGERLINE_MERCHANT_SIGNING_SECRETS=<old>,<new>`. Roll out. Every notification now
   carries two `v1` values, and merchants still verifying with the old secret keep working.
2. **Ask the merchant** to verify with the new secret (a receiver that accepts any matching `v1` needs no other
   change).
3. **Remove** the old secret: `LEDGERLINE_MERCHANT_SIGNING_SECRETS=<new>`. Roll out. Rows still pending are signed
   at delivery time, so they carry the new signature.

If a secret leaks, do the same steps without waiting, and accept that deliveries signed with the leaked secret are
rejected once it is removed; the senders retry them, newly signed.

## Read the metrics

| Where | Who | What |
|---|---|---|
| `GET /api/v1/stats` | anyone | The console's metrics strip: received, applied, duplicates blocked, signatures rejected, outbox pending and dead, `countingSince` |
| `GET /actuator/prometheus` | VIEWER or ADMIN | Every meter in Prometheus format |
| OTLP | your collector | Traces and metrics, when `OTEL_EXPORTER_OTLP_ENDPOINT` is set |

```bash
curl -s localhost:8080/api/v1/stats
curl -s -u local-viewer:local-dev-only-viewer-password localhost:8080/actuator/prometheus | grep '^ledgerline_'
```

Counters are per instance and reset on restart; use `rate()` / `increase()` across instances.

### What to alert on

| Signal | Meaning | Suggested alert (not yet configured: the H3 monitors check health from outside, Sentry reports errors) |
|---|---|---|
| `ledgerline_outbox_oldest_pending_age_seconds` | Age of the oldest undelivered notification | above 15 min: a merchant is down or the relay is stuck |
| `ledgerline_outbox_dead_total` | Notifications that exhausted 8 attempts | any increase: replay after the merchant recovers (below) |
| `ledgerline_outbox_pending` | Backlog | sustained growth |
| `ledgerline_outbox_watchdog_released_total` | Deliveries abandoned by a dying instance | increases outside deploys |
| `ledgerline_webhook_rejected_total{reason}` | Invalid, expired or missing signatures | sudden rise: misconfigured secret (after a rotation) or an attack |
| `ledgerline_webhook_failures_total` | Webhooks answered 500 and rolled back | any sustained rate |
| `ledgerline_webhook_duplicates_total`, `_stale_total` | Duplicates and out-of-order events absorbed | informational; this is the system working |
| `ledgerline_webhook_processing_seconds`, `ledgerline_outbox_delivery_seconds{outcome}` | Latency timers | p95 regressions |

Reconciliation also writes `RECONCILIATION_MISMATCH` audit rows every 5 minutes when MockPay's ledger and order
statuses disagree; they appear on the order's timeline.

### Correlating a request

Send `X-Request-Id: <uuid>` (or read the generated one from the response). It is on every log line of the request
(`correlationId`), on audit rows, and in `prod` JSON logs next to `traceId`, `spanId` and `orderId`.

## Common incidents

**A merchant was down and notifications are DEAD.**

```bash
curl -s -u "$VIEWER_USER:$VIEWER_PASSWORD" 'https://<host>/api/v1/admin/outbox?status=DEAD'
curl -s -X POST -u "$ADMIN_USER:$ADMIN_PASSWORD" -H "Idempotency-Key: replay-<id>-$(date +%s)" \
  https://<host>/api/v1/admin/outbox/<id>/replay
```

Or sign in to the console's Outbox page as ADMIN and use Replay. Each replay writes an `OUTBOX_REPLAYED` audit row
naming the operator.

**`ledgerline_webhook_rejected_total` jumps after a deploy.** A secret was removed or mistyped. Restore the previous
`LEDGERLINE_MOCKPAY_WEBHOOK_SECRETS` value; the provider retries the rejected deliveries.

**Clients get `409 idempotency-request-in-progress` for a long time.** The process died between commit and storing
the response. The key clears after 24 h; check the order's state with `GET /api/v1/orders/{id}` meanwhile.

**Public clients get `429`.** 240 requests per minute per IP on the API, 10 chaos starts per minute. Behind a proxy,
check `LEDGERLINE_TRUSTED_PROXIES`; unset, every client appears to share the proxy's IP.
