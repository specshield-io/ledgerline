variable "name" {
  description = "App name: ECR repository, ECS service and task family, log group, target group and role prefix."
  type        = string
}

# ---- Placement ----

variable "cluster_arn" {
  description = "ECS cluster ARN (module cluster)."
  type        = string
}

variable "vpc_id" {
  description = "VPC id."
  type        = string
}

variable "public_subnet_ids" {
  description = "Subnets for the tasks (public, with a public IP; no NAT gateway)."
  type        = list(string)
}

variable "tasks_security_group_id" {
  description = "Security group for the tasks (module cluster)."
  type        = string
}

variable "https_listener_arn" {
  description = "HTTPS listener of the shared load balancer (module cluster)."
  type        = string
}

variable "host_name" {
  description = "Public host name routed to this app, for example ledgerline.labs.example.com."
  type        = string
}

variable "listener_rule_priority" {
  description = "Unique priority of this app's host-name rule on the HTTPS listener."
  type        = number
}

# ---- Task ----

variable "image_tag" {
  description = "Image tag for the task definition Terraform creates. Later deploys register their own revisions (git SHA tags)."
  type        = string
  default     = "initial"
}

variable "cpu" {
  description = "Task vCPU units (256 = 0.25 vCPU)."
  type        = number
  default     = 256
}

variable "memory" {
  description = "Task memory in MiB."
  type        = number
  default     = 1024
}

variable "cpu_architecture" {
  description = "X86_64, or ARM64 when the deploy workflow builds an arm64 image."
  type        = string
  default     = "X86_64"

  validation {
    condition     = contains(["X86_64", "ARM64"], var.cpu_architecture)
    error_message = "cpu_architecture must be X86_64 or ARM64."
  }
}

variable "container_port" {
  description = "Port the container listens on."
  type        = number
  default     = 8080
}

variable "desired_count" {
  description = "Number of tasks."
  type        = number
  default     = 1
}

variable "health_check_path" {
  description = "Load balancer health check path."
  type        = string
  default     = "/actuator/health"
}

variable "environment" {
  description = "Plain (non-secret) environment variables."
  type        = map(string)
  default     = {}
}

variable "secret_environment" {
  description = "Secret environment variables: variable name => parameter name under ssm_prefix (in generated_secrets or operator_secrets)."
  type        = map(string)
  default     = {}
}

variable "ssm_prefix" {
  description = "SSM Parameter Store path for this app's parameters, for example /ledgerline/prod."
  type        = string
}

variable "generated_secrets" {
  description = "Parameters Terraform fills with a random value: name => length (letters and digits)."
  type        = map(number)
  default     = {}
}

variable "generated_secrets_version" {
  description = "Increase to regenerate every generated secret (then run db-bootstrap and redeploy)."
  type        = number
  default     = 1
}

variable "operator_secrets" {
  description = "Parameters an operator creates with the AWS CLI before the first deploy (for example a BCrypt hash)."
  type        = set(string)
  default     = []
}

variable "log_retention_days" {
  description = "CloudWatch Logs retention."
  type        = number
  default     = 14
}

variable "images_to_keep" {
  description = "ECR lifecycle: number of images kept."
  type        = number
  default     = 20
}

# ---- Database ----

variable "db_host" {
  description = "Host name of the shared RDS instance. Leave the db_* variables null for an app without a database."
  type        = string
  default     = null
}

variable "db_port" {
  description = "Port of the shared RDS instance."
  type        = number
  default     = 5432
}

variable "db_name" {
  description = "This app's database, or null for an app without one (no db-bootstrap task is created)."
  type        = string
  default     = null
}

variable "db_user" {
  description = "This app's login role (owner of nothing but its tables; no CREATEDB, CREATEROLE or superuser). With db_owner_user set, the restricted role the app logs in as."
  type        = string
  default     = null
}

variable "db_password_parameter" {
  description = "Name (in generated_secrets) of the parameter holding db_user's password."
  type        = string
  default     = null
}

variable "db_owner_user" {
  description = "Optional separate schema owner that runs the migrations (the app then logs in as db_user with only the grants its migrations give it). Null: db_user owns its tables."
  type        = string
  default     = null
}

variable "db_owner_password_parameter" {
  description = "Name (in generated_secrets) of the parameter holding db_owner_user's password."
  type        = string
  default     = null
}

variable "db_app_group_role" {
  description = "With db_owner_user: a NOLOGIN group role (for example agentgate_runtime) that db_user joins; the app's migrations grant to it. Null: none."
  type        = string
  default     = null
}

variable "db_master_secret_arn" {
  description = "Secrets Manager secret of the RDS master user (read only by the db-bootstrap task)."
  type        = string
  default     = null
}

variable "db_bootstrap_image" {
  description = "Image with psql for the db-bootstrap task."
  type        = string
  default     = "public.ecr.aws/docker/library/postgres:17-alpine@sha256:f9cf3e1f0066f0eb0c48707d864f0ac5941e9ff454a072077d97a4d278d07d73"
}

# ---- Deploys ----

variable "github_oidc_subject_prefix" {
  description = "Start of the GitHub OIDC token's sub claim for the repository whose main branch may deploy this app: \"repo:owner/name\", or \"repo:owner@<id>/name@<id>\" when the repository uses immutable subject claims."
  type        = string

  validation {
    condition     = startswith(var.github_oidc_subject_prefix, "repo:") && !endswith(var.github_oidc_subject_prefix, ":")
    error_message = "Use the form repo:owner/name or repo:owner@<id>/name@<id>, without the :ref part."
  }
}

variable "github_oidc_provider_arn" {
  description = "IAM OIDC provider for token.actions.githubusercontent.com."
  type        = string
}

variable "health_check_grace_period_seconds" {
  description = "Seconds ECS ignores load balancer health checks after a task starts. Must exceed the app's startup time."
  type        = number
  default     = 90
}
