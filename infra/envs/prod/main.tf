# Production environment: Ledgerline on ECS Fargate behind a shared load balancer, with one shared RDS instance.
# Designed for more apps: AgentGate (H4) adds two `module "service"` blocks with their own host names and databases.
# Synthetic data only. Procedures: docs/runbook.md.

locals {
  name               = "ledgerline"
  certificate_domain = "labs.${var.domain}"
  ledgerline_host    = "ledgerline.labs.${var.domain}"
}

module "network" {
  source = "../../modules/network"

  name       = local.name
  cidr_block = "10.0.0.0/16"
}

module "cluster" {
  source = "../../modules/cluster"

  name                = "specshield-labs"
  vpc_id              = module.network.vpc_id
  vpc_cidr_block      = module.network.vpc_cidr_block
  public_subnet_ids   = module.network.public_subnet_ids
  certificate_domain  = local.certificate_domain
  deletion_protection = var.deletion_protection
}

module "database" {
  source = "../../modules/database"

  name                     = "specshield-labs"
  vpc_id                   = module.network.vpc_id
  subnet_ids               = module.network.private_subnet_ids
  client_security_group_id = module.cluster.tasks_security_group_id
  deletion_protection      = var.deletion_protection
}

module "ledgerline" {
  source = "../../modules/service"

  name                    = local.name
  cluster_arn             = module.cluster.cluster_arn
  vpc_id                  = module.network.vpc_id
  public_subnet_ids       = module.network.public_subnet_ids
  tasks_security_group_id = module.cluster.tasks_security_group_id
  https_listener_arn      = module.cluster.https_listener_arn
  host_name               = local.ledgerline_host
  listener_rule_priority  = 100
  cpu_architecture        = "X86_64" # the deploy workflow builds linux/amd64
  desired_count           = var.ledgerline_desired_count

  ssm_prefix = "/ledgerline/prod"
  generated_secrets = {
    "db-password"              = 32
    "mockpay-webhook-secrets"  = 48
    "merchant-signing-secrets" = 48
  }
  operator_secrets = ["admin-password-hash"]

  # Variable names as in docs/runbook.md ("Configure the prod profile"). prod,demo: the hosted demo, with the payment
  # simulator and the built-in demo merchant (application.yml).
  environment = {
    SPRING_PROFILES_ACTIVE     = "prod,demo"
    LEDGERLINE_DB_URL          = "jdbc:postgresql://${module.database.address}:${module.database.port}/ledgerline?sslmode=require"
    LEDGERLINE_DB_USER         = "ledgerline_app"
    LEDGERLINE_MERCHANT_URL    = "http://localhost:8080/demo/merchant-sink"
    LEDGERLINE_ADMIN_USERNAME  = var.ledgerline_admin_username
    LEDGERLINE_TRUSTED_PROXIES = module.network.vpc_cidr_block # the load balancer adds X-Forwarded-For
    # Sentry (H3): off while the DSNs are empty. Release = the image's git SHA (set by the image build).
    SENTRY_ENVIRONMENT = "production"
    SENTRY_DSN         = var.sentry_dsn
    SENTRY_BROWSER_DSN = var.sentry_browser_dsn
  }
  secret_environment = {
    LEDGERLINE_DB_PASSWORD              = "db-password"
    LEDGERLINE_MOCKPAY_WEBHOOK_SECRETS  = "mockpay-webhook-secrets"
    LEDGERLINE_MERCHANT_SIGNING_SECRETS = "merchant-signing-secrets"
    LEDGERLINE_ADMIN_PASSWORD_HASH      = "admin-password-hash"
  }

  db_host               = module.database.address
  db_port               = module.database.port
  db_name               = "ledgerline"
  db_user               = "ledgerline_app"
  db_password_parameter = "db-password"
  db_master_secret_arn  = module.database.master_secret_arn

  github_oidc_subject_prefix = var.github_oidc_subject_prefix
  github_oidc_provider_arn   = local.github_oidc_provider_arn
}

# ---- GitHub Actions OIDC provider (one per AWS account) ----------------------------------------------------------

resource "aws_iam_openid_connect_provider" "github" {
  count = var.create_github_oidc_provider ? 1 : 0

  url            = "https://token.actions.githubusercontent.com"
  client_id_list = ["sts.amazonaws.com"]
}

data "aws_iam_openid_connect_provider" "github" {
  count = var.create_github_oidc_provider ? 0 : 1

  url = "https://token.actions.githubusercontent.com"
}

locals {
  github_oidc_provider_arn = var.create_github_oidc_provider ? aws_iam_openid_connect_provider.github[0].arn : data.aws_iam_openid_connect_provider.github[0].arn
}
