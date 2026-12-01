#!/usr/bin/env bash
set -euo pipefail

API_URL="${PORTFOLENS_API_URL:-http://localhost:8081}"
EMAIL="${PORTFOLENS_DEMO_EMAIL:-demo@portfolens.test}"
PASSWORD="${PORTFOLENS_DEMO_PASSWORD:-test12345678}"
PORTFOLIO_NAME="PortfoLens Demo Portfolio"
PORTFOLIO_DESCRIPTION="DEMO ONLY: synthetic illustrative market data with backdated transactions."
YEARS="${PORTFOLENS_DEMO_YEARS:-1}"

command -v curl >/dev/null || { echo "curl is required" >&2; exit 1; }
command -v jq >/dev/null || { echo "jq is required" >&2; exit 1; }

api() {
  local method="$1" path="$2" token="${3:-}" data="${4:-}" idempotency="${5:-}"
  local args=(-fsS -X "$method" "${API_URL}${path}" -H 'Accept: application/json')
  [[ -n "$token" ]] && args+=(-H "Authorization: Bearer $token")
  [[ -n "$idempotency" ]] && args+=(-H "Idempotency-Key: $idempotency")
  if [[ -n "$data" ]]; then args+=(-H 'Content-Type: application/json' --data "$data"); fi
  curl "${args[@]}"
}

register_payload="$(jq -nc --arg name 'PortfoLens Demo Investor' --arg email "$EMAIL" --arg password "$PASSWORD" '{fullName:$name,email:$email,password:$password}')"
# Existing demo account registration may return 409; login below verifies it.
curl -sS -o /dev/null -X POST "${API_URL}/api/auth/register" -H 'Content-Type: application/json' --data "$register_payload" || true
login_payload="$(jq -nc --arg email "$EMAIL" --arg password "$PASSWORD" '{email:$email,password:$password}')"
token="$(api POST /api/auth/login '' "$login_payload" | jq -er '.accessToken')"

portfolios="$(api GET /api/portfolios "$token")"
portfolio_id="$(jq -r --arg name "$PORTFOLIO_NAME" '.[] | select(.name==$name) | .id' <<<"$portfolios" | head -n1)"
if [[ -z "$portfolio_id" ]]; then
  portfolio_payload="$(jq -nc --arg name "$PORTFOLIO_NAME" --arg description "$PORTFOLIO_DESCRIPTION" '{name:$name,description:$description}')"
  portfolio_id="$(api POST /api/portfolios "$token" "$portfolio_payload" | jq -er '.id')"
fi

stocks="$(api GET /api/market/stocks "$token")"
today="$(date -u +%F)"
symbols=(INFY TCS HDFCBANK)
quantities=(10 6 8)

for index in "${!symbols[@]}"; do
  symbol="${symbols[$index]}"
  stock_id="$(jq -er --arg symbol "$symbol" '.[] | select(.symbol==$symbol) | .id' <<<"$stocks")"
  price_history="$(api GET "/api/market/stocks/${symbol}/history?period=${YEARS}y" "$token")"
  for months in 9 6 3; do
    requested="$(date -u -d "$today - ${months} months" +%F)"
    # Select a real observation on or after the target date to avoid weekends.
    trade_date="$(jq -er --arg requested "$requested" '[.[] | select(.trading_date >= $requested)] | sort_by(.trading_date) | .[0].trading_date' <<<"$price_history")"
    price="$(awk 'BEGIN{srand(); printf "%.2f", 800 + rand() * 100}')"
    qty="${quantities[$index]}"
    payload="$(jq -nc --arg stockId "$stock_id" --arg date "${trade_date}T10:00:00Z" --argjson price "$price" --argjson quantity "$qty" '{stockId:$stockId,transactionType:"BUY",quantity:$quantity,price:$price,transactionDate:$date}')"
    key="portfolens-demo-${symbol,,}-${trade_date}"
    api POST "/api/portfolios/${portfolio_id}/transactions" "$token" "$payload" "$key" >/dev/null
    echo "Recorded backdated BUY $qty $symbol at illustrative price $price on $trade_date."
  done
done

echo "Demo account: $EMAIL (password: $PASSWORD)"
echo "Portfolio ID: $portfolio_id"
echo "Check Risk: ${API_URL}/api/analytics/risk/portfolios/${portfolio_id}?years=${YEARS}"
echo "Check MPT:  ${API_URL}/api/analytics/mpt/portfolios/${portfolio_id}?years=${YEARS}"
