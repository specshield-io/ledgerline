variable "domain" {
  description = "The Cloudflare zone, for example specshieldlab.com."
  type        = string
}

variable "state_bucket" {
  description = "S3 bucket holding infra/envs/prod state (the load balancer name and the certificate records)."
  type        = string
}

variable "region" {
  description = "Region of the state bucket."
  type        = string
  default     = "us-east-1"
}

variable "labs_hosts" {
  description = "Hosts under labs.<domain> served by the shared load balancer (DNS only)."
  type        = set(string)
  default     = ["ledgerline", "agentgate", "auth"]
}

variable "status_page_ready" {
  description = "The Better Stack status page exists with custom domain status.<domain> (infra/monitoring applied): create the status CNAME."
  type        = bool
  default     = false
}

variable "pages_project_domain" {
  description = "The website's Cloudflare Pages domain (<project>.pages.dev); www is a proxied CNAME to it."
  type        = string
}

# ---- E-mail authentication ----

variable "spf_includes" {
  description = "Senders allowed to use @<domain> as envelope sender: Cloudflare Email Routing (forwarding). Add _spf.google.com if Google Workspace sends from this domain. Resend uses its own send.<domain> envelope domain."
  type        = list(string)
  default     = ["_spf.mx.cloudflare.net"]
}

variable "google_dkim_txt" {
  description = "Google Workspace DKIM public key record (Admin console, Apps, Gmail, Authenticate email), as one string starting v=DKIM1. Empty: no DKIM record yet."
  type        = string
  default     = ""
}

variable "dmarc_policy" {
  description = "DMARC policy: none (monitor) first, quarantine after 14 days of clean aggregate reports, reject later."
  type        = string
  default     = "none"

  validation {
    condition     = contains(["none", "quarantine", "reject"], var.dmarc_policy)
    error_message = "dmarc_policy must be none, quarantine or reject."
  }
}

variable "dmarc_report_address" {
  description = "Mailbox for DMARC aggregate reports (rua)."
  type        = string
}

variable "security_contact" {
  description = "Address CAs report certificate problems to (CAA iodef)."
  type        = string
}
