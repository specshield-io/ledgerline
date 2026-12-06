terraform {
  required_version = ">= 1.11.0"

  required_providers {
    cloudflare = {
      source  = "cloudflare/cloudflare"
      version = "5.30.0"
    }
  }

  # Same state bucket as infra/envs/prod: terraform init -backend-config=../envs/prod/backend.hcl
  backend "s3" {
    key          = "specshield/dns/terraform.tfstate"
    encrypt      = true
    use_lockfile = true
  }
}

# Token: export CLOUDFLARE_API_TOKEN, limited to this zone with Zone Read, DNS Edit and Single Redirect Edit
# (docs/runbook.md, "DNS"). Never in a file in git.
provider "cloudflare" {}
