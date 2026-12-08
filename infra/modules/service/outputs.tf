output "ecr_repository_url" {
  description = "Image repository."
  value       = aws_ecr_repository.this.repository_url
}

output "ecr_repository_name" {
  description = "Image repository name."
  value       = aws_ecr_repository.this.name
}

output "service_name" {
  description = "ECS service name."
  value       = aws_ecs_service.this.name
}

output "task_family" {
  description = "Task definition family."
  value       = aws_ecs_task_definition.this.family
}

output "log_group_name" {
  description = "CloudWatch log group (app and db-bootstrap streams)."
  value       = aws_cloudwatch_log_group.this.name
}

output "db_bootstrap_task_family" {
  description = "Task definition family of the db-bootstrap task, or null for an app without a database."
  value       = one(aws_ecs_task_definition.db_bootstrap[*].family)
}

output "deploy_role_arn" {
  description = "Role the GitHub Actions deploy workflow assumes (repository variable AWS_DEPLOY_ROLE_ARN)."
  value       = aws_iam_role.deploy.arn
}

output "operator_parameter_names" {
  description = "Parameters an operator must create before the first deploy."
  value       = [for n in sort(tolist(var.operator_secrets)) : "${var.ssm_prefix}/${n}"]
}
