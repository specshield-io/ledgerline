#!/usr/bin/env bash
# Monthly cost review (H3): what AWS charged and how much of it credits covered, this month and the last three, and
# where each AWS budget stands. Remaining credit balance and expiry dates are not in any AWS API: the script prints
# the console page that shows them. Read-only. Cost Explorer bills $0.01 per API request (this script makes 2).
#
#   AWS_PROFILE=... scripts/aws/cost-review.sh
#
# Needs aws (v2) and jq; GNU or BSD date.
set -euo pipefail

first_of_month() { date -u +%Y-%m-01; }
months_ago() { # first day of the month N months ago
  if date -u -v-1m +%Y >/dev/null 2>&1; then date -u -v1d -v-"$1"m +%Y-%m-%d; else date -u -d "$(first_of_month) -$1 month" +%Y-%m-%d; fi
}
tomorrow() {
  if date -u -v+1d +%Y >/dev/null 2>&1; then date -u -v+1d +%Y-%m-%d; else date -u -d tomorrow +%Y-%m-%d; fi
}

start=$(months_ago 3)
end=$(tomorrow)
account=$(aws sts get-caller-identity --query Account --output text)

echo "AWS account ${account}: charges by month, before and after credits (USD)"
aws ce get-cost-and-usage --time-period "Start=${start},End=${end}" --granularity MONTHLY \
  --metrics UnblendedCost --group-by Type=DIMENSION,Key=RECORD_TYPE --output json |
  jq -r '
    ["month", "usage", "credits", "you pay"],
    (.ResultsByTime[] |
      (.Groups | map({(.Keys[0]): (.Metrics.UnblendedCost.Amount | tonumber)}) | add // {}) as $g |
      [.TimePeriod.Start[0:7],
       (($g.Usage // 0) * 100 | round / 100 + 0 | tostring),
       (($g.Credit // 0) * 100 | round / 100 | tostring),
       ([$g[]] | add // 0 | . * 100 | round / 100 + 0 | tostring)])
    | @tsv' | column -t -s $'\t'

echo
echo "Top services this month (before credits):"
aws ce get-cost-and-usage --time-period "Start=$(first_of_month),End=${end}" --granularity MONTHLY \
  --metrics UnblendedCost --filter '{"Dimensions":{"Key":"RECORD_TYPE","Values":["Usage"]}}' \
  --group-by Type=DIMENSION,Key=SERVICE --output json |
  jq -r '[.ResultsByTime[0].Groups[] | {s: .Keys[0], a: (.Metrics.UnblendedCost.Amount | tonumber)}]
         | sort_by(-.a) | .[:8][] | "  \(.a * 100 | round / 100)\t\(.s)"' | column -t -s $'\t'

echo
echo "Budgets (actual and forecast this month):"
aws budgets describe-budgets --account-id "$account" --output json |
  jq -r '.Budgets[]? | "  \(.BudgetName): actual \(.CalculatedSpend.ActualSpend.Amount // "0") / limit \(.BudgetLimit.Amount) \(.BudgetLimit.Unit), forecast \(.CalculatedSpend.ForecastedSpend.Amount // "n/a")"'

echo
echo "Credit balance and expiry dates: https://us-east-1.console.aws.amazon.com/billing/home#/credits"
