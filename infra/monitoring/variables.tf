variable "domain" {
  description = "Apex domain; the website is www.<domain>, the demos are <app>.labs.<domain>."
  type        = string
}

variable "status_page_subdomain" {
  description = "Better Stack subdomain of the status page (<subdomain>.betteruptime.com), unique across Better Stack."
  type        = string
  default     = "specshieldlab"
}

variable "check_frequency_seconds" {
  description = "Seconds between checks. The free plan allows 180 (3 min) at the shortest; paid plans 30 or 60."
  type        = number
  default     = 180

  validation {
    condition     = contains([30, 45, 60, 120, 180, 300, 600, 900, 1800], var.check_frequency_seconds)
    error_message = "Use one of Better Stack's frequencies: 30, 45, 60, 120, 180, 300, 600, 900 or 1800 seconds."
  }
}

variable "agentgate_live" {
  description = "AgentGate is deployed: unpause its health and MCP monitors and show them on the status page."
  type        = bool
  default     = false
}

variable "mcp_path" {
  description = "Path of AgentGate's MCP endpoint (Streamable HTTP); without a token it must answer 401."
  type        = string
  default     = "/mcp"
}

variable "paid_plan" {
  description = "True on a paid Better Stack plan: adds phone-app push alerts and certificate-expiry alerts, which the free plan rejects."
  type        = bool
  default     = false
}
