# H3 DNS for the Cloudflare zone. Records that already existed when this stack was written are adopted with import
# blocks (imports.tf), so the first apply does not recreate anything that is live.
#
# Not managed here (Terraform leaves records it does not know about alone):
# - Cloudflare Email Routing: the MX records and its DKIM key (cf2024-1._domainkey), which Cloudflare manages.
# - Resend (the website's contact form): send, rsend and resend._domainkey, created from Resend's domain setup.
# - google-site-verification TXT.
# - The apex to www redirect: a Single Redirect rule in the dashboard (Rules, Redirect Rules), 301 to
#   https://www.<domain> with path and query kept. It needs no DNS beyond the proxied apex record below.

data "cloudflare_zone" "this" {
  filter = {
    name = var.domain
  }
}

data "terraform_remote_state" "prod" {
  backend = "s3"
  config = {
    bucket = var.state_bucket
    key    = "ledgerline/prod/terraform.tfstate"
    region = var.region
  }
}

locals {
  zone_id = data.cloudflare_zone.this.zone_id
  alb     = data.terraform_remote_state.prod.outputs.load_balancer_dns_name
}

# ---- Website: www on Cloudflare Pages (proxied), the apex redirects to it -----------------------------------------

resource "cloudflare_dns_record" "www" {
  zone_id = local.zone_id
  name    = "www.${var.domain}"
  type    = "CNAME"
  content = var.pages_project_domain
  proxied = true
  ttl     = 1
  comment = "Website (Cloudflare Pages)"
}

# The apex needs a proxied record for the redirect rule to run on; 192.0.2.1 (TEST-NET-1) is never contacted.
# The redirect rule itself is in the dashboard (see the top of this file).
resource "cloudflare_dns_record" "apex" {
  zone_id = local.zone_id
  name    = var.domain
  type    = "A"
  content = "192.0.2.1"
  proxied = true
  ttl     = 1
  comment = "Placeholder for the apex to www redirect rule"
}

# ---- Demos: *.labs to the AWS load balancer, DNS only -------------------------------------------------------------
# DNS only (grey cloud), not proxied: TLS is the ACM certificate on the load balancer end to end, and the app sees the
# real client address. Proxied, every request would reach the load balancer from a Cloudflare address, so the
# per-IP rate limiter would put all visitors behind one Cloudflare data centre into one bucket, unless the app
# trusted Cloudflare's published ranges (which change) or CF-Connecting-IP, and the load balancer only accepted
# Cloudflare's ranges (otherwise both headers could be forged by calling the load balancer directly). See
# docs/runbook.md, "DNS".

resource "cloudflare_dns_record" "labs" {
  for_each = var.labs_hosts

  zone_id = local.zone_id
  name    = "${each.key}.labs.${var.domain}"
  type    = "CNAME"
  content = local.alb
  proxied = false
  ttl     = 1
  comment = "AWS load balancer (infra/envs/prod), DNS only"
}

# Validates the *.labs certificate and lets ACM renew it. Keep it as long as the certificate exists.
resource "cloudflare_dns_record" "acm_validation" {
  for_each = { for r in data.terraform_remote_state.prod.outputs.acm_validation_records : trimsuffix(r.name, ".") => r }

  zone_id = local.zone_id
  name    = each.key
  type    = each.value.type
  content = trimsuffix(each.value.value, ".")
  proxied = false
  ttl     = 1
  comment = "ACM DNS validation for *.labs (infra/envs/prod)"
}

# ---- Status page: Better Stack (infra/monitoring) ------------------------------------------------------------------

# Only once the status page exists in Better Stack with this custom domain: a CNAME to a hosted service where the name
# is not yet claimed could be claimed by someone else's account (subdomain takeover).
resource "cloudflare_dns_record" "status" {
  count = var.status_page_ready ? 1 : 0

  zone_id = local.zone_id
  name    = "status.${var.domain}"
  type    = "CNAME"
  content = "statuspage.betteruptime.com"
  proxied = false
  ttl     = 1
  comment = "Better Stack status page (infra/monitoring)"
}

# ---- CAA: which CAs may issue certificates for this domain --------------------------------------------------------
# Amazon (ACM, *.labs), Let's Encrypt and Google Trust Services (Cloudflare's edge certificates for www and the apex,
# and the Better Stack status page). Cloudflare adds its own CAs' issue and issuewild records automatically for
# proxied hosts. Once any issuewild record exists, only issuewild decides wildcard certificates, so Amazon needs its
# own issuewild record or ACM could not renew the *.labs wildcard.

locals {
  caa = {
    issue_amazon      = { tag = "issue", value = "amazon.com" }
    issuewild_amazon  = { tag = "issuewild", value = "amazon.com" }
    issue_letsencrypt = { tag = "issue", value = "letsencrypt.org" }
    issue_google      = { tag = "issue", value = "pki.goog" }
    iodef             = { tag = "iodef", value = "mailto:${var.security_contact}" }
  }
}

resource "cloudflare_dns_record" "caa" {
  for_each = local.caa

  zone_id = local.zone_id
  name    = var.domain
  type    = "CAA"
  ttl     = 1
  data = {
    flags = 0
    tag   = each.value.tag
    value = each.value.value
  }
}

# ---- E-mail authentication: SPF, DKIM, DMARC ----------------------------------------------------------------------

resource "cloudflare_dns_record" "spf" {
  zone_id = local.zone_id
  name    = var.domain
  type    = "TXT"
  content = "\"v=spf1 ${join(" ", [for i in var.spf_includes : "include:${i}"])} ~all\""
  ttl     = 1
  comment = "SPF"
}

resource "cloudflare_dns_record" "dkim_google" {
  count = var.google_dkim_txt == "" ? 0 : 1

  zone_id = local.zone_id
  name    = "google._domainkey.${var.domain}"
  type    = "TXT"
  content = "\"${var.google_dkim_txt}\""
  ttl     = 1
  comment = "DKIM, Google Workspace"
}

resource "cloudflare_dns_record" "dmarc" {
  zone_id = local.zone_id
  name    = "_dmarc.${var.domain}"
  type    = "TXT"
  content = "\"v=DMARC1; p=${var.dmarc_policy}; rua=mailto:${var.dmarc_report_address}; adkim=r; aspf=r; fo=1\""
  ttl     = 1
  comment = "DMARC: none for 14 days of reports, then quarantine (docs/runbook.md, \"E-mail\")"
}
