#!/usr/bin/env bash
# Runs a db-bootstrap ECS task: creates or updates an app's login role(s) and database in the shared RDS instance, using
# the passwords in SSM. Idempotent. Run it once before the app's first deploy and again after rotating a database
# password. The database has no public endpoint, so the task runs inside the VPC.
#
#   AWS_PROFILE=... scripts/aws/db-bootstrap.sh                          # Ledgerline (output db_bootstrap)
#   AWS_PROFILE=... scripts/aws/db-bootstrap.sh agentgate_db_bootstrap   # AgentGate (owner + app roles)
#
# Needs aws (v2), terraform (initialised in infra/envs/prod) and jq.
set -euo pipefail

cd "$(dirname "$0")/../../infra/envs/prod"
cfg=$(terraform output -json "${1:-db_bootstrap}")
cluster=$(jq -r .cluster <<<"$cfg")
task_definition=$(jq -r .task_definition <<<"$cfg")
subnets=$(jq -r '.subnets | join(",")' <<<"$cfg")
security_group=$(jq -r .security_group <<<"$cfg")
log_group=$(jq -r .log_group <<<"$cfg")

echo "Starting ${task_definition} on ${cluster}"
task=$(aws ecs run-task --cluster "$cluster" --task-definition "$task_definition" --launch-type FARGATE --count 1 \
  --network-configuration "awsvpcConfiguration={subnets=[${subnets}],securityGroups=[${security_group}],assignPublicIp=ENABLED}" \
  --query 'tasks[0].taskArn' --output text)
echo "Task ${task}; waiting for it to stop"
aws ecs wait tasks-stopped --cluster "$cluster" --tasks "$task"

result=$(aws ecs describe-tasks --cluster "$cluster" --tasks "$task" \
  --query 'tasks[0].{code: containers[0].exitCode, reason: stoppedReason}' --output json)
echo "--- log (${log_group}, stream prefix db-bootstrap) ---"
aws logs tail "$log_group" --log-stream-name-prefix "db-bootstrap/db-bootstrap/${task##*/}" --since 15m --format short || true

code=$(jq -r .code <<<"$result")
if [ "$code" != "0" ]; then
  echo "db-bootstrap FAILED: exit code ${code}, $(jq -r .reason <<<"$result")" >&2
  exit 1
fi
echo "db-bootstrap succeeded"
