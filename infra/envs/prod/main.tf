# Production environment: Ledgerline and AgentGate on ECS Fargate behind a shared load balancer, with one shared RDS
# instance. AgentGate (H4) is two services from specshield-io/agentgate: the app and its authorization server.
# Synthetic data only. Procedures: docs/runbook.md.

locals {
  name               = "ledgerline"
  certificate_domain = "labs.${var.domain}"
  ledgerline_host    = "ledgerline.labs.${var.domain}"

  agentgate_host      = "agentgate.labs.${var.domain}"
  agentgate_auth_host = "auth.labs.${var.domain}"
  agentgate_url       = "https://${local.agentgate_host}"
  agentgate_auth_url  = "https://${local.agentgate_auth_host}"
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

  extra_container_ports = [9000] # agentgate-auth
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
  operator_secrets = ["admin-password-hash", "checker-password-hash"]

  # Variable names as in docs/runbook.md ("Configure the prod profile"). prod,demo: the hosted demo, with the payment
  # simulator and the built-in demo merchant (application.yml).
  environment = {
    SPRING_PROFILES_ACTIVE      = "prod,demo"
    LEDGERLINE_DB_URL           = "jdbc:postgresql://${module.database.address}:${module.database.port}/ledgerline?sslmode=require"
    LEDGERLINE_DB_USER          = "ledgerline_app"
    LEDGERLINE_MERCHANT_URL     = "http://localhost:8080/demo/merchant-sink"
    LEDGERLINE_ADMIN_USERNAME   = var.ledgerline_admin_username
    LEDGERLINE_CHECKER_USERNAME = var.ledgerline_checker_username
    LEDGERLINE_TRUSTED_PROXIES  = module.network.vpc_cidr_block # the load balancer adds X-Forwarded-For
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
    LEDGERLINE_CHECKER_PASSWORD_HASH    = "checker-password-hash"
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

# ---- AgentGate (H4): the authorization server and the app ------------------------------------------------------
# Synthetic data only. The agent playground is off (no Anthropic key, no spend); turning it on is in
# specshield-io/agentgate docs/deploy.md. Both services trust X-Forwarded-* from the load balancer (private addresses
# only, Tomcat's default), so redirects and links use https.

module "agentgate_auth" {
  source = "../../modules/service"

  health_check_grace_period_seconds = 240 # Spring Boot on 0.25 vCPU takes 100-125 s to start

  name                    = "agentgate-auth"
  cluster_arn             = module.cluster.cluster_arn
  vpc_id                  = module.network.vpc_id
  public_subnet_ids       = module.network.public_subnet_ids
  tasks_security_group_id = module.cluster.tasks_security_group_id
  https_listener_arn      = module.cluster.https_listener_arn
  host_name               = local.agentgate_auth_host
  listener_rule_priority  = 120
  cpu_architecture        = "X86_64" # the deploy workflow builds linux/amd64
  container_port          = 9000
  health_check_path       = "/actuator/health/readiness"
  # Exactly one: sign-ins, consents, registered clients and signing keys live in memory (AgentGate README, section 10).
  desired_count = 1

  ssm_prefix = "/agentgate-auth/prod"
  generated_secrets = {
    # Shown on the login page: every demo persona uses it (synthetic accounts).
    "demo-password" = 16
    # The playground backend's client. Prod expects a {bcrypt} hash, so this random value matches no secret: the
    # client cannot sign in until an operator sets a hash (docs/deploy.md, "Turn on the playground").
    "playground-client-secret" = 48
  }

  environment = {
    SPRING_PROFILES_ACTIVE          = "prod"
    SERVER_FORWARD_HEADERS_STRATEGY = "native"
    AGENTGATE_AUTH_ISSUER           = local.agentgate_auth_url
    AGENTGATE_PUBLIC_URL            = local.agentgate_url
  }
  secret_environment = {
    AGENTGATE_DEMO_PASSWORD            = "demo-password"
    AGENTGATE_PLAYGROUND_CLIENT_SECRET = "playground-client-secret"
  }

  github_oidc_subject_prefix = var.agentgate_github_oidc_subject_prefix
  github_oidc_provider_arn   = local.github_oidc_provider_arn
}

module "agentgate" {
  source = "../../modules/service"

  health_check_grace_period_seconds = 240 # Spring Boot on 0.25 vCPU takes 100-125 s to start

  name                    = "agentgate"
  cluster_arn             = module.cluster.cluster_arn
  vpc_id                  = module.network.vpc_id
  public_subnet_ids       = module.network.public_subnet_ids
  tasks_security_group_id = module.cluster.tasks_security_group_id
  https_listener_arn      = module.cluster.https_listener_arn
  host_name               = local.agentgate_host
  listener_rule_priority  = 110
  cpu_architecture        = "X86_64"
  health_check_path       = "/actuator/health/readiness"
  desired_count           = var.agentgate_desired_count

  ssm_prefix = "/agentgate/prod"
  generated_secrets = {
    "db-password"           = 32
    "db-migration-password" = 32
  }

  environment = {
    SPRING_PROFILES_ACTIVE          = "prod"
    SERVER_FORWARD_HEADERS_STRATEGY = "native"
    AGENTGATE_PUBLIC_URL            = local.agentgate_url
    AGENTGATE_AUTH_ISSUER           = local.agentgate_auth_url
    AGENTGATE_AUTH_JWK_SET_URI      = "${local.agentgate_auth_url}/oauth2/jwks"
    # Flyway runs as the schema owner; the app logs in as a member of agentgate_runtime, which has only the grants of
    # AgentGate's afterMigrate callback (no UPDATE, DELETE or TRUNCATE on the audit tables; ADR 0002, TwoDatabaseRolesIT).
    AGENTGATE_DB_URL             = "jdbc:postgresql://${module.database.address}:${module.database.port}/agentgate?sslmode=require"
    AGENTGATE_DB_USER            = "agentgate_app"
    AGENTGATE_DB_MIGRATION_USER  = "agentgate_owner"
    AGENTGATE_PLAYGROUND_ENABLED = "false"
    # Browser-based MCP clients allowed to call /mcp: MCP Inspector on the visitor's own machine.
    AGENTGATE_MCP_ALLOWED_ORIGINS = "http://localhost:6274,http://127.0.0.1:6274"
  }
  secret_environment = {
    AGENTGATE_DB_PASSWORD           = "db-password"
    AGENTGATE_DB_MIGRATION_PASSWORD = "db-migration-password"
  }

  db_host                     = module.database.address
  db_port                     = module.database.port
  db_name                     = "agentgate"
  db_user                     = "agentgate_app"
  db_password_parameter       = "db-password"
  db_owner_user               = "agentgate_owner"
  db_owner_password_parameter = "db-migration-password"
  db_app_group_role           = "agentgate_runtime"
  db_master_secret_arn        = module.database.master_secret_arn

  github_oidc_subject_prefix = var.agentgate_github_oidc_subject_prefix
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
