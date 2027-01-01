variable "region" {
  description = "AWS region (US East for US buyers)."
  type        = string
  default     = "us-east-1"
}

variable "domain" {
  description = "Apex domain; apps are served at <app>.labs.<domain> with a certificate for *.labs.<domain>."
  type        = string
}

variable "github_repository" {
  description = "owner/name of the repository whose main branch deploys Ledgerline."
  type        = string
  default     = "specshield-io/ledgerline"
}

# The repository issues immutable subject claims (owner and repository IDs in the sub claim, so a deleted and re-created
# repository of the same name cannot deploy). See it with: gh api repos/<owner>/<name>/actions/oidc/customization/sub
variable "github_oidc_subject_prefix" {
  description = "Start of the sub claim of the repository's GitHub OIDC tokens, without the :ref part."
  type        = string
  default     = "repo:specshield-io@317316025/ledgerline@1468809285"
}

variable "create_github_oidc_provider" {
  description = "Create the account's GitHub OIDC provider. Set false if the account already has one."
  type        = bool
  default     = true
}

variable "ledgerline_admin_username" {
  description = "Username of the console's ADMIN account (its BCrypt hash is the SSM parameter admin-password-hash)."
  type        = string
  default     = "admin"
}

variable "ledgerline_checker_username" {
  description = "Username of the second ADMIN account, who approves another admin's break resolution (its BCrypt hash is the SSM parameter checker-password-hash)."
  type        = string
  default     = "checker"
}

variable "ledgerline_desired_count" {
  description = "Number of Ledgerline tasks."
  type        = number
  default     = 1
}

variable "deletion_protection" {
  description = "Deletion protection on the database and the load balancer. Set false only to destroy the stack."
  type        = bool
  default     = true
}

variable "alert_email" {
  description = "Receives budget and cost anomaly alerts."
  type        = string
}

variable "monthly_budget_usd" {
  description = "Monthly budget, before credits; alerts at 50, 80 and 100 % (and at 100 % forecast)."
  type        = number
  default     = 100
}

variable "create_anomaly_monitor" {
  description = "Create a Cost Anomaly Detection monitor by service. Set false if the account already has one."
  type        = bool
  default     = true
}

variable "anomaly_threshold_usd" {
  description = "Minimum total impact of an anomaly that triggers an e-mail."
  type        = number
  default     = 10
}

variable "sentry_dsn" {
  description = "Sentry DSN of the Ledgerline backend project (Spring Boot). Empty turns backend error reporting off."
  type        = string
  default     = ""
  sensitive   = true
}

variable "sentry_browser_dsn" {
  description = "Sentry DSN of the operations console project (React). Public by design; empty turns it off."
  type        = string
  default     = ""
}

variable "agentgate_github_oidc_subject_prefix" {
  description = "Start of the GitHub OIDC sub claim for specshield-io/agentgate, whose main branch deploys both AgentGate services (immutable subject form, like github_oidc_subject_prefix)."
  type        = string
  default     = "repo:specshield-io@317316025/agentgate@1484983517"
}

variable "agentgate_desired_count" {
  description = "Running tasks of the AgentGate app (the authorization server always runs exactly one)."
  type        = number
  default     = 1
}
