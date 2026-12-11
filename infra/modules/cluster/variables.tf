variable "name" {
  description = "Name of the ECS cluster and the load balancer, and prefix of the security groups."
  type        = string
}

variable "vpc_id" {
  description = "VPC id."
  type        = string
}

variable "vpc_cidr_block" {
  description = "VPC CIDR, for egress from the tasks to RDS and the VPC resolver."
  type        = string
}

variable "public_subnet_ids" {
  description = "Public subnets for the load balancer."
  type        = list(string)
}

variable "certificate_domain" {
  description = "The certificate covers *.<certificate_domain>, for example labs.example.com."
  type        = string
}

variable "container_port" {
  description = "Port every app container listens on."
  type        = number
  default     = 8080
}

variable "extra_container_ports" {
  description = "Other ports some containers listen on (the AgentGate authorization server uses 9000)."
  type        = set(number)
  default     = []
}

variable "deletion_protection" {
  description = "Refuse to delete the load balancer."
  type        = bool
  default     = true
}
