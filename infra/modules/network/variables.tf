variable "name" {
  description = "Name prefix for the VPC and its resources."
  type        = string
}

variable "cidr_block" {
  description = "VPC CIDR. Subnets take /24s from it: public at .0 and .1, private at .10 and .11."
  type        = string
  default     = "10.0.0.0/16"
}
