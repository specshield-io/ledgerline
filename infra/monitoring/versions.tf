terraform {
  required_version = ">= 1.11.0"

  required_providers {
    betteruptime = {
      source  = "BetterStackHQ/better-uptime"
      version = "0.22.5"
    }
  }

  # Same state bucket as infra/envs/prod: terraform init -backend-config=../envs/prod/backend.hcl
  backend "s3" {
    key          = "specshield/monitoring/terraform.tfstate"
    encrypt      = true
    use_lockfile = true
  }
}

# Token: export BETTERUPTIME_API_TOKEN (Better Stack, Settings, API tokens, an Uptime token). Never in a file in git.
provider "betteruptime" {}
