output "cluster_name" {
  description = "ECS cluster name."
  value       = aws_ecs_cluster.this.name
}

output "cluster_arn" {
  description = "ECS cluster ARN."
  value       = aws_ecs_cluster.this.arn
}

output "https_listener_arn" {
  description = "HTTPS listener to attach host-name rules to."
  value       = aws_lb_listener.https.arn
}

output "alb_dns_name" {
  description = "Point each app's host name at this (CNAME in Cloudflare)."
  value       = aws_lb.this.dns_name
}

output "tasks_security_group_id" {
  description = "Security group for every app task."
  value       = aws_security_group.tasks.id
}

output "acm_validation_records" {
  description = "CNAME records to create in Cloudflare (DNS only) so ACM can validate the certificate."
  value = [for o in aws_acm_certificate.this.domain_validation_options : {
    name  = o.resource_record_name
    type  = o.resource_record_type
    value = o.resource_record_value
  }]
}
