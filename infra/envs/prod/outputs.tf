output "ledgerline_url" {
  description = "Public URL of the demo."
  value       = "https://${local.ledgerline_host}"
}

output "dns_records" {
  description = "Create these in Cloudflare (DNS only, grey cloud): the app host name and the ACM validation records."
  value = concat(
    [{ name = local.ledgerline_host, type = "CNAME", value = module.cluster.alb_dns_name }],
    module.cluster.acm_validation_records,
  )
}

output "github_actions_variables" {
  description = "Repository variables for .github/workflows/deploy.yml (Settings > Secrets and variables > Actions > Variables)."
  value = {
    AWS_REGION            = var.region
    AWS_DEPLOY_ROLE_ARN   = module.ledgerline.deploy_role_arn
    ECR_REPOSITORY        = module.ledgerline.ecr_repository_name
    ECS_CLUSTER           = module.cluster.cluster_name
    ECS_SERVICE           = module.ledgerline.service_name
    LEDGERLINE_PUBLIC_URL = "https://${local.ledgerline_host}"
  }
}

output "db_bootstrap" {
  description = "Inputs for scripts/aws/db-bootstrap.sh."
  value = {
    cluster         = module.cluster.cluster_name
    task_definition = module.ledgerline.db_bootstrap_task_family
    subnets         = module.network.public_subnet_ids
    security_group  = module.cluster.tasks_security_group_id
    log_group       = module.ledgerline.log_group_name
  }
}

output "operator_parameters" {
  description = "SecureString parameters to create with the AWS CLI before the first deploy."
  value       = module.ledgerline.operator_parameter_names
}

# Read by infra/dns (terraform_remote_state): the CNAME target for every *.labs host and the certificate records.
output "load_balancer_dns_name" {
  description = "DNS name of the shared load balancer; every *.labs host is a CNAME to it."
  value       = module.cluster.alb_dns_name
}

output "acm_validation_records" {
  description = "DNS records that validate (and renew) the *.labs certificate."
  value       = module.cluster.acm_validation_records
}

# ---- AgentGate ---------------------------------------------------------------------------------------------------

output "agentgate_urls" {
  description = "Public URLs of the AgentGate app (portal, REST, MCP) and its authorization server."
  value       = { app = local.agentgate_url, auth = local.agentgate_auth_url }
}

output "agentgate_github_actions_variables" {
  description = "Repository variables for specshield-io/agentgate .github/workflows/deploy.yml."
  value = {
    AWS_REGION               = var.region
    ECS_CLUSTER              = module.cluster.cluster_name
    AWS_DEPLOY_ROLE_ARN_APP  = module.agentgate.deploy_role_arn
    ECR_REPOSITORY_APP       = module.agentgate.ecr_repository_name
    ECS_SERVICE_APP          = module.agentgate.service_name
    AWS_DEPLOY_ROLE_ARN_AUTH = module.agentgate_auth.deploy_role_arn
    ECR_REPOSITORY_AUTH      = module.agentgate_auth.ecr_repository_name
    ECS_SERVICE_AUTH         = module.agentgate_auth.service_name
    AGENTGATE_PUBLIC_URL     = local.agentgate_url
    AGENTGATE_AUTH_URL       = local.agentgate_auth_url
  }
}

output "agentgate_db_bootstrap" {
  description = "Inputs for scripts/aws/db-bootstrap.sh agentgate_db_bootstrap."
  value = {
    cluster         = module.cluster.cluster_name
    task_definition = module.agentgate.db_bootstrap_task_family
    subnets         = module.network.public_subnet_ids
    security_group  = module.cluster.tasks_security_group_id
    log_group       = module.agentgate.log_group_name
  }
}
