output "vpc_id" {
  description = "VPC id."
  value       = aws_vpc.this.id
}

output "vpc_cidr_block" {
  description = "VPC CIDR (the load balancer's addresses are inside it)."
  value       = aws_vpc.this.cidr_block
}

output "public_subnet_ids" {
  description = "Public subnets: load balancer and Fargate tasks."
  value       = aws_subnet.public[*].id
}

output "private_subnet_ids" {
  description = "Private subnets: RDS."
  value       = aws_subnet.private[*].id
}
