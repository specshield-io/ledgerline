# One small RDS PostgreSQL 17 instance shared by every app (one database and one login role per app, created by the
# service module's db-bootstrap task). Private subnets, reachable only from the ECS task security group, TLS required.
# The master password is created and rotated by RDS in Secrets Manager; it never passes through Terraform.

resource "aws_db_subnet_group" "this" {
  name       = var.name
  subnet_ids = var.subnet_ids

  tags = { Name = var.name }
}

resource "aws_security_group" "db" {
  name        = "${var.name}-db"
  description = "PostgreSQL, reachable only from the ECS tasks"
  vpc_id      = var.vpc_id

  tags = { Name = "${var.name}-db" }
}

resource "aws_vpc_security_group_ingress_rule" "db_from_tasks" {
  security_group_id            = aws_security_group.db.id
  description                  = "PostgreSQL from the ECS tasks"
  referenced_security_group_id = var.client_security_group_id
  ip_protocol                  = "tcp"
  from_port                    = 5432
  to_port                      = 5432
}

resource "aws_db_parameter_group" "this" {
  name        = "${var.name}-postgres17"
  family      = "postgres17"
  description = "Ledgerline: TLS required, slow statements logged"

  # Static on RDS (AWS stores it as pending-reboot; without this Terraform shows a diff on every plan). It is also the
  # PostgreSQL 15+ default, so TLS is required from the first boot.
  parameter {
    name         = "rds.force_ssl"
    value        = "1"
    apply_method = "pending-reboot"
  }

  parameter {
    name  = "log_min_duration_statement"
    value = "500"
  }

  lifecycle {
    create_before_destroy = true
  }
}

#trivy:ignore:AVD-AWS-0176 IAM database authentication is not used: the apps authenticate with a password from SSM.
#trivy:ignore:AVD-AWS-0133 Performance Insights is not enabled to stay within the smallest instance's cost.
resource "aws_db_instance" "this" {
  identifier     = var.name
  engine         = "postgres"
  engine_version = var.engine_version
  instance_class = var.instance_class

  allocated_storage = var.allocated_storage_gb
  storage_type      = "gp3"
  storage_encrypted = true

  username                    = var.master_username
  manage_master_user_password = true

  db_subnet_group_name   = aws_db_subnet_group.this.name
  vpc_security_group_ids = [aws_security_group.db.id]
  parameter_group_name   = aws_db_parameter_group.this.name
  publicly_accessible    = false
  multi_az               = false
  network_type           = "IPV4"
  ca_cert_identifier     = "rds-ca-rsa2048-g1"

  backup_retention_period   = var.backup_retention_days
  backup_window             = "07:00-07:30"         # UTC, 02:00 US Eastern
  maintenance_window        = "sun:08:00-sun:08:30" # UTC, after the backup
  copy_tags_to_snapshot     = true
  delete_automated_backups  = false
  deletion_protection       = var.deletion_protection
  skip_final_snapshot       = false
  final_snapshot_identifier = "${var.name}-final"

  auto_minor_version_upgrade      = true
  allow_major_version_upgrade     = false
  apply_immediately               = false
  enabled_cloudwatch_logs_exports = ["postgresql"]

  tags = { Name = var.name }

  # The export writes to this group; created first so its retention applies.
  depends_on = [aws_cloudwatch_log_group.postgresql]
}

#trivy:ignore:AVD-AWS-0017 Default CloudWatch encryption; the log holds no secrets.
resource "aws_cloudwatch_log_group" "postgresql" {
  name              = "/aws/rds/instance/${var.name}/postgresql"
  retention_in_days = var.log_retention_days
}
