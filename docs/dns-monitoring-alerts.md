# DNS, monitoring, alerts and cost caps (H3)

The checklist for everything around the running demo: DNS records, e-mail authentication, uptime monitoring and the
status page, error reporting, cost guardrails and the synthetic journey check. Most of it is code:

| Part | Where | How it runs |
|---|---|---|
| DNS records, CAA, SPF/DKIM/DMARC | `infra/dns` (Cloudflare provider) | `terraform apply`, by hand |
| Apex to www redirect | A Single Redirect rule in the Cloudflare dashboard | Already live; checked below |
| Uptime monitors, alerts, status page | `infra/monitoring` (Better Stack provider) | `terraform apply`, by hand |
| Error reporting | Sentry SDKs in the API and the console; DSNs in `infra/envs/prod` | Deploy workflow |
| Synthetic journey (HOST-T05) | `.github/workflows/synthetic.yml` | GitHub Actions, every 30 minutes |
| Cost review | `scripts/aws/cost-review.sh`, `docs/ops/monthly-review.ics` | You, first weekday of each month |

The three Terraform stacks share the state bucket of `infra/envs/prod` (keys `specshield/dns/...` and
`specshield/monitoring/...`). CI runs `fmt`, `validate`, `tflint` and Trivy on them (HOST-T06, HOST-T07).

## 1. DNS (Cloudflare)

### Records

| Name | Type | Target | Proxy | Why |
|---|---|---|---|---|
| `www` | CNAME | `<project>.pages.dev` | Proxied | Website on Cloudflare Pages |
| apex | A `192.0.2.1` | (placeholder) | Proxied | The redirect rule (dashboard, Rules, Redirect Rules) answers first with a 301 to `https://www.<domain>`, keeping path and query; the address is never contacted |
| `ledgerline.labs`, `agentgate.labs`, `auth.labs` | CNAME | the load balancer (`terraform output load_balancer_dns_name` in `infra/envs/prod`) | **DNS only** | See below |
| `_<hash>.labs` | CNAME | `_<hash>.acm-validations.aws` | DNS only | Validates and renews the `*.labs` certificate; keep it |
| `status` | CNAME | `statuspage.betteruptime.com` | DNS only | Better Stack status page. Created only with `status_page_ready = true`, after the status page exists: a CNAME to a hosted service where the name is not yet claimed can be claimed by someone else (subdomain takeover) |
| apex | CAA | `issue amazon.com`, `issuewild amazon.com`, `issue letsencrypt.org`, `issue pki.goog`, `iodef mailto:security@` | | Only these CAs may issue certificates. Cloudflare adds its own CAs (`issue` and `issuewild`) for proxied hosts; because that creates `issuewild` records, Amazon needs `issuewild` too, or ACM could not renew the `*.labs` wildcard |
| apex, `google._domainkey`, `_dmarc` | TXT | SPF, DKIM, DMARC | | Section 2 |

Not in Terraform, so Terraform never touches them: the MX records and DKIM key of Cloudflare Email Routing (managed by Cloudflare), the Resend records of the website's contact form (`send`, `rsend`, `resend._domainkey`), and the `google-site-verification` TXT record.

**DNS only for the demos, not proxied.** The load balancer holds the ACM certificate and terminates TLS. The
app's rate limiter counts requests per client address: it takes the last `X-Forwarded-For` entry added by a
trusted proxy, and only the load balancer (the VPC range) is trusted (`LEDGERLINE_TRUSTED_PROXIES`).

- **DNS only (chosen):** browsers connect straight to the load balancer, so the address it appends to
  `X-Forwarded-For` is the visitor's. Each visitor gets their own rate-limit bucket. There is no Cloudflare WAF or cache
  in front of the demos; AWS Shield Standard covers the load balancer.
- **Proxied with Full (strict):** TLS would still be checked end to end (Cloudflare validates the ACM certificate), but
  every request would reach the load balancer from a Cloudflare address. The app would rate-limit per Cloudflare data
  centre, so all visitors in one region would share 60 requests a minute. Fixing that means trusting Cloudflare's
  published IP ranges (they change) or reading `CF-Connecting-IP`. It also means restricting the load balancer's
  security group to those ranges; otherwise anyone calling the load balancer directly can forge either header.
  That is more moving parts than a demo needs.

The website (`www`, apex) is proxied: Cloudflare Pages requires it, and the site has no per-IP logic.

### First apply

1. **Cloudflare API token** (dash.cloudflare.com, Profile, API Tokens, Create Token, template **Edit zone DNS**):
   - Permissions: Zone, DNS, Edit (from the template), plus Zone, Zone, Read.
   - Zone Resources: Include, Specific zone, the domain.
   - Save it in your password manager. In the terminal you use for Terraform (not in a file in git):
     ```bash
     read -rs "CLOUDFLARE_API_TOKEN?Cloudflare token: " && export CLOUDFLARE_API_TOKEN
     ```
2. `cd infra/dns`, copy `terraform.tfvars.example` to `terraform.tfvars` (git-ignored) and fill it in.
3. `terraform init -backend-config=../envs/prod/backend.hcl`.
4. **Adopt the records that already exist** so Terraform does not create duplicates. `imports.tf` lists them with their
   Cloudflare record IDs (`zone_id/record_id`). For another zone, list the IDs with
   `curl -s -H "Authorization: Bearer $CLOUDFLARE_API_TOKEN" "https://api.cloudflare.com/client/v4/zones/<zone id>/dns_records?per_page=100" | jq -r '.result[] | [.id, .type, .name, .content] | @tsv'`.
5. `terraform plan -out=dns.tfplan`. Check that the plan only **updates** adopted records (comments, TTLs, the DMARC
   value) and **creates** the missing ones. A replace or destroy of `www` or the apex means the import or
   `pages_project_domain` is wrong.
6. `terraform apply dns.tfplan`, then check:
   ```bash
   dig +short CAA specshieldlab.com
   curl -sI https://specshieldlab.com/some/path?x=1 | grep -i location   # https://www.specshieldlab.com/some/path?x=1
   ```

## 2. E-mail authentication

`specshieldlab.com` receives mail through Cloudflare Email Routing (forwarding to your inbox) and sends the website's
contact-form mail through Resend, which signs with DKIM (`resend._domainkey`) and uses `send.<domain>` as its envelope
domain. Google Workspace runs on `specshield.io`.

1. **SPF:** one TXT record at the apex, from `spf_includes`. The default allows Email Routing:
   `v=spf1 include:_spf.mx.cloudflare.net ~all`. A domain may have only one SPF record. If Google Workspace ever
   sends as `@specshieldlab.com` (a secondary or alias domain), add `_spf.google.com`.
2. **DKIM** (from the provider): Resend and Email Routing already publish theirs. For Google Workspace, if it sends
   from this domain: Google Admin console, Apps, Google Workspace, Gmail, Authenticate email, select the
   domain, Generate new record (2048-bit, prefix `google`). Copy the TXT value into `google_dkim_txt` and apply.
   Then click **Start authentication** in the Admin console.
3. **DMARC:** starts at `p=none` with aggregate reports (`rua`) to `dmarc_report_address` (`dmarc@<domain>`). Create
   that address as an Email Routing rule to your inbox (Email, Email Routing, Routing rules, Create address), or turn on Cloudflare's free DMARC Management (Email, DMARC Management),
   which gives you a report address and a dashboard. Use that address as `dmarc_report_address`.
4. **After 14 days of reports:** if every legitimate sender (Google, Email Routing forwards, the contact form's
   provider) passes SPF or DKIM aligned, set `dmarc_policy = "quarantine"` and apply. Put the date in your calendar
   on the day you apply step 3. Move to `reject` after another month without surprises.

`specshield.io` (Google Workspace, DNS at Namecheap) already has SPF, DKIM and `p=quarantine`. Its DMARC record has no
`rua` yet. In Namecheap, change it to `v=DMARC1; p=quarantine; rua=mailto:<report address>; fo=1` to start
receiving reports.

## 3. Uptime monitoring, alerts and status page (Better Stack)

| Monitor | URL | Passes when |
|---|---|---|
| Website | `https://www.<domain>/` | 2xx |
| Ledgerline demo | `https://ledgerline.labs.<domain>/actuator/health` | 2xx |
| AgentGate demo | `https://agentgate.labs.<domain>/actuator/health` | 2xx (paused until `agentgate_live = true`) |
| AgentGate MCP endpoint | `https://agentgate.labs.<domain>/mcp` | **401** without a token: anything else means down or open (paused until AgentGate is live) |

The monitors check from the US and the EU, and an incident opens only when a second region confirms. On the free plan
you get alerts by e-mail. The free plan rejects push alerts in the Better Stack phone app and the 14-day certificate
expiry warning (HTTP 422 "Please upgrade your account"). `paid_plan = true` turns both on after an upgrade. The public
status page at `status.<domain>` shows the website and the demos, with 90 days of history.

**Check interval: 3 minutes, not 1.** Better Stack's free plan checks at most every 3 minutes, and 1-minute checks
need a paid plan (about $29/month). To switch later, set `check_frequency_seconds = 60` and apply.

1. Sign up at betterstack.com (the free plan) with the alert e-mail address.
2. Settings, API tokens: copy the **Uptime** API token. If onboarding asks which integrations you want, tick
   Cloudflare (it only tailors the tips) and skip any connection step. Save the token without echoing it (bash or zsh):
   `printf 'Token: '; stty -echo; read t; stty echo; echo; printf 'export BETTERUPTIME_API_TOKEN=%s\n' "$t" >> ~/.config/specshield/tokens.env; unset t`
   and load it with `set -a; . ~/.config/specshield/tokens.env; set +a` before running Terraform.
3. `cd infra/monitoring`, copy `terraform.tfvars.example` to `terraform.tfvars`, then
   `terraform init -backend-config=../envs/prod/backend.hcl`, `terraform plan -out=mon.tfplan`, `terraform apply mon.tfplan`.
4. In Better Stack, open your profile and use **Send test alert** to check that the e-mail arrives. On a paid plan,
   also install the Better Stack phone app, allow notifications and set `paid_plan = true`.
5. Set `status_page_ready = true` in `infra/dns/terraform.tfvars` and apply `infra/dns`; that creates the `status`
   CNAME. Better Stack issues the certificate for `status.<domain>` once the
   CNAME resolves, which can take up to an hour. Until then, the page is at `https://<subdomain>.betteruptime.com`.
6. When AgentGate is deployed, set `agentgate_live = true` and apply.

## 4. Error reporting (Sentry)

The API and the console report errors to Sentry when a DSN is set; with no DSN (the default, and in every test),
Sentry is off.

| | API (Spring Boot) | Console (React) |
|---|---|---|
| SDK | `io.sentry:sentry-spring-boot-4` and `sentry-logback` | `@sentry/react`, loaded as a separate chunk only when enabled |
| What is reported | Unhandled exceptions and every ERROR log line (a 500 problem response is logged at ERROR) | Uncaught errors and unhandled promise rejections |
| Environment tag | `SENTRY_ENVIRONMENT` (`production` on AWS, `local` otherwise) | The same, from `GET /api/v1/meta` |
| Release | The image's git SHA (`LEDGERLINE_GIT_SHA`) | The same |
| Personal data | `send-default-pii: false`: no client IP, user, cookies or `Authorization`; no request bodies | Every `dataCollection` category off, and `beforeSend` removes the user, cookies and credential and address headers |
| Tracing, replay | Off | Off |

`SentryIT` checks it end to end: a failing request with credentials, a cookie and `X-Forwarded-For` produces an event
tagged with environment and release, and none of those values are in it.

1. Sign up at sentry.io (the free Developer plan). Create two projects: **Spring Boot** (`ledgerline-api`) and
   **React** (`ledgerline-console`). Copy each DSN (Project settings, Client Keys).
2. In each project, open Settings, Security & Privacy. Turn on **Data Scrubber**, **Use Default Scrubbers** and
   **Prevent Storing of IP Addresses**. This scrubs server-side as a second layer.
3. Alerts: keep the default "new issue" alert rule with e-mail. Optionally install the Sentry phone app.
4. In `infra/envs/prod/terraform.tfvars`, set `sentry_dsn` and `sentry_browser_dsn`. Then plan and apply; the plan
   replaces only the task definition.
5. Run the Deploy workflow (Actions, Deploy, Run workflow). It copies the newest task definition, which now has the
   DSNs, and reuses the image already pushed.
6. Check: `curl -s https://ledgerline.labs.<domain>/api/v1/meta | jq .sentry` shows the console DSN. The console's
   Content-Security-Policy now allows the DSN's host in `connect-src`.

## 5. Cost guardrails

| Guardrail | Where | State |
|---|---|---|
| AWS Budgets: monthly budget, e-mail at 50/80/100 % actual and 100 % forecast, credits not counted | `infra/envs/prod/cost.tf` (H2) | Live |
| AWS Cost Anomaly Detection by service, e-mail above $10 impact | The account's existing monitor (`create_anomaly_monitor = false`) | Live |
| Credits: balance, expiry, what they cover | `scripts/aws/cost-review.sh`, plus Billing, Credits in the console (no API shows balance or expiry) | Monthly review |
| Anthropic Console monthly spend limit | console.anthropic.com, Settings, Limits: set a monthly limit of about $30 and an e-mail notification at about $20 | By hand, once (needed for AgentGate) |
| Cloudflare | Free plan; no paid add-ons (Argo, Load Balancing, Workers Paid) | Check monthly |
| Monthly review reminder | `docs/ops/monthly-review.ics`: first weekday of each month, 9:30, with the checklist | Import it into your calendar |

The budget counts the whole AWS account, credits excluded. If the account also runs other workloads, raise
`monthly_budget_usd` to cover them, or the 80 % and 100 % alerts fire every month and stop meaning anything. The
specshieldlab.com account runs about $75 a month of other workloads, so its budget is $175 (`terraform.tfvars`).

To import the reminder: Google Calendar, Settings, Import & export, Import, choose `docs/ops/monthly-review.ics`.
In Apple Calendar or Outlook, open the file.

## 6. Synthetic journey check (HOST-T05)

`.github/workflows/synthetic.yml` runs every 30 minutes, at :07 and :37. It runs the Playwright test LL-E01 (the
happy-path scenario in the console reaches PAID within 5 s, and the timeline shows Received and Applied) against
`LEDGERLINE_PUBLIC_URL`, retrying once. It uses the same pinned Playwright image as the e2e job.

- On failure, it opens an issue labelled `synthetic-check` with a link to the run and its Playwright report. If an
  issue is already open, it adds a comment instead. The next passing run closes the issue.
- GitHub e-mails new issues to repository watchers. Watch the repository ("Participating and @mentions" is not
  enough; choose "All activity", or "Custom" with Issues).
- GitHub pauses scheduled workflows in a repository with no activity for 60 days. A push or a manual run (Actions,
  Synthetic check, Run workflow) resumes them.
- Each run creates one demo order. The nightly reset at 03:00 UTC clears them.
