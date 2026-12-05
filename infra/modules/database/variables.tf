variable "name" {
  description = "Identifier of the RDS instance and prefix of its resources."
  type        = string
}

variable "vpc_id" {
  description = "VPC of the instance."
  type        = string
}

variable "subnet_ids" {
  description = "Private subnets (two availability zones) for the DB subnet group."
  type        = list(string)
}

variable "client_security_group_id" {
  description = "Security group of the ECS tasks, the only clients allowed on port 5432."
  type        = string
}

variable "engine_version" {
  description = "PostgreSQL major version; RDS picks the default minor and applies minor upgrades in the maintenance window."
  type        = string
  default     = "17"
}

variable "instance_class" {
  description = "RDS instance class."
  type        = string
  default     = "db.t4g.micro"
}

variable "allocated_storage_gb" {
  description = "gp3 storage in GB."
  type        = number
  default     = 20
}

variable "master_username" {
  description = "Master user. Its password is managed by RDS in Secrets Manager."
  type        = string
  default     = "ledgerline_admin"
}

variable "backup_retention_days" {
  description = "Automated backup retention."
  type        = number
  default     = 7
}

variable "deletion_protection" {
  description = "Refuse to delete the instance. Turn off only to tear the stack down on purpose."
  type        = bool
  default     = true
}

variable "log_retention_days" {
  description = "Retention of the exported PostgreSQL log."
  type        = number
  default     = 14
}
