# H3 monitoring: Better Stack checks each public endpoint from US and EU, alerts by e-mail (plus the Better Stack phone
# app on a paid plan), and publishes status.<domain>. The free plan has 10 monitors, 1 status page and 3-minute checks;
# it rejects push alerts and certificate-expiry alerts (HTTP 422), so both follow var.paid_plan.
# AgentGate's monitors exist from day one but stay paused until var.agentgate_live.

locals {
  monitors = {
    website = {
      name          = "Website"
      url           = "https://www.${var.domain}/"
      expected_code = null
      live          = true
      section       = "Website"
    }
    ledgerline = {
      name          = "Ledgerline demo"
      url           = "https://ledgerline.labs.${var.domain}/actuator/health"
      expected_code = null
      live          = true
      section       = "Demos"
    }
    agentgate = {
      name          = "AgentGate demo"
      url           = "https://agentgate.labs.${var.domain}/actuator/health"
      expected_code = null
      live          = var.agentgate_live
      section       = "Demos"
    }
    # An MCP endpoint that answers anything but 401 without a token is down or, worse, open.
    agentgate_mcp = {
      name          = "AgentGate MCP endpoint"
      url           = "https://agentgate.labs.${var.domain}${var.mcp_path}"
      expected_code = 401
      live          = var.agentgate_live
      section       = "Demos"
    }
  }
}

resource "betteruptime_monitor" "this" {
  for_each = local.monitors

  pronounceable_name    = each.value.name
  url                   = each.value.url
  monitor_type          = each.value.expected_code == null ? "status" : "expected_status_code"
  expected_status_codes = each.value.expected_code == null ? null : [each.value.expected_code]
  check_frequency       = var.check_frequency_seconds
  regions               = ["us", "eu"]
  request_timeout       = 15
  confirmation_period   = 60  # a second region must agree before an incident opens
  recovery_period       = 180 # up for 3 minutes before the incident resolves
  verify_ssl            = true
  ssl_expiration        = var.paid_plan ? 14 : null # alert 14 days before the certificate expires (paid)
  follow_redirects      = false
  paused                = !each.value.live

  # Alerts: e-mail, plus the Better Stack phone app on a paid plan. No calls or SMS.
  email = true
  push  = var.paid_plan
  call  = false
  sms   = false
}

resource "betteruptime_status_page" "this" {
  company_name             = "SpecShield Labs"
  company_url              = "https://www.${var.domain}"
  contact_url              = "https://www.${var.domain}/contact"
  subdomain                = var.status_page_subdomain
  custom_domain            = "status.${var.domain}" # CNAME status -> statuspage.betteruptime.com (infra/dns)
  timezone                 = "Eastern Time (US & Canada)"
  history                  = 90
  design                   = "v2"
  layout                   = "vertical"
  theme                    = "light"
  subscribable             = false
  hide_from_search_engines = false
}

resource "betteruptime_status_page_section" "this" {
  for_each = { for i, name in ["Website", "Demos"] : name => i }

  status_page_id = betteruptime_status_page.this.id
  name           = each.key
  position       = each.value
}

resource "betteruptime_status_page_resource" "this" {
  for_each = { for key, m in local.monitors : key => m if m.live }

  status_page_id         = betteruptime_status_page.this.id
  status_page_section_id = betteruptime_status_page_section.this[each.value.section].id
  resource_id            = betteruptime_monitor.this[each.key].id
  resource_type          = "Monitor"
  public_name            = each.value.name
  widget_type            = "history"
}
