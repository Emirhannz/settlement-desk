#!/bin/bash
set -euo pipefail

root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$root"

integrations=false
aspire=false
case "${1:-}" in
  '') ;;
  --integrations) integrations=true ;;
  --aspire) integrations=true; aspire=true ;;
  *) printf '%s\n' 'Kullanım: scripts/dev-local.sh [--integrations | --aspire]' >&2; exit 2 ;;
esac
if (( $# > 1 )); then
  printf '%s\n' 'Kullanım: scripts/dev-local.sh [--integrations | --aspire]' >&2
  exit 2
fi

tools=(brew node npm curl lsof)
backend_port="${SETTLEMENT_BACKEND_PORT:-8080}"
frontend_port="${SETTLEMENT_FRONTEND_PORT:-5173}"
ports=("$backend_port" "$frontend_port")
if "$integrations"; then
  tools+=(dotnet)
  ports+=(8081 5080)
fi
if "$aspire"; then
  tools+=(npx)
  ports+=(18888 4317 4318)
fi
for tool in "${tools[@]}"; do
  if ! command -v "$tool" >/dev/null; then
    printf 'Gerekli komut bulunamadı: %s\n' "$tool" >&2
    exit 1
  fi
done

for port in "${ports[@]}"; do
  if lsof -nP -iTCP:"$port" -sTCP:LISTEN -t >/dev/null 2>&1; then
    printf '%s portu kullanımda. Settlement Desk zaten açıksa http://127.0.0.1:%s adresini kullan.\n' "$port" "$frontend_port" >&2
    exit 1
  fi
done

export JAVA_HOME="$(brew --prefix openjdk@25)/libexec/openjdk.jdk/Contents/Home"
export PATH="$JAVA_HOME/bin:$PATH"
pg_bin="$(brew --prefix postgresql@18)/bin"
if [[ ! -x "$JAVA_HOME/bin/java" || ! -x "$pg_bin/pg_isready" ]]; then
  printf '%s\n' 'Java 25 ve PostgreSQL 18 gerekli. Kurulum: brew install openjdk@25 postgresql@18' >&2
  exit 1
fi

pg_ready() {
  "$pg_bin/pg_isready" -q -h 127.0.0.1 -p 5432
}
if ! pg_ready; then
  brew services run postgresql@18
fi
for ((attempt = 0; attempt < 20; attempt++)); do
  if pg_ready; then break; fi
  sleep 1
done
if ! pg_ready; then
  printf '%s\n' 'PostgreSQL 5432 portunda hazır değil. brew services list çıktısını kontrol et.' >&2
  exit 1
fi

export SPRING_DATASOURCE_URL="${SPRING_DATASOURCE_URL:-jdbc:postgresql://127.0.0.1:5432/settlement}"
export SPRING_DATASOURCE_USERNAME="${SPRING_DATASOURCE_USERNAME:-settlement}"
export SPRING_DATASOURCE_PASSWORD="${SPRING_DATASOURCE_PASSWORD:-settlement-local-db}"
export APP_OPERATOR_PASSWORD="${APP_OPERATOR_PASSWORD:-settlement-local-operator}"
export APP_REVIEWER_PASSWORD="${APP_REVIEWER_PASSWORD:-settlement-local-reviewer}"

(
  cd "$root/frontend"
  lock_hash="$(shasum -a 256 package-lock.json | cut -d ' ' -f 1)"
  if [[ ! -x node_modules/.bin/vite || ! -f node_modules/.settlement-lock ]] ||
     [[ "$(cat node_modules/.settlement-lock)" != "$lock_hash" ]]; then
    npm ci
    printf '%s\n' "$lock_hash" > node_modules/.settlement-lock
  fi
)

backend_pid=''
frontend_pid=''
soap_pid=''
bank_pid=''
aspire_pid=''
cleanup() {
  trap - EXIT
  if [[ -n "$frontend_pid" ]]; then kill -TERM -- "-$frontend_pid" 2>/dev/null || true; fi
  if [[ -n "$backend_pid" ]]; then kill -TERM -- "-$backend_pid" 2>/dev/null || true; fi
  if [[ -n "$soap_pid" ]]; then kill -TERM -- "-$soap_pid" 2>/dev/null || true; fi
  if [[ -n "$bank_pid" ]]; then kill -TERM -- "-$bank_pid" 2>/dev/null || true; fi
  if [[ -n "$aspire_pid" ]]; then kill -TERM -- "-$aspire_pid" 2>/dev/null || true; fi
  wait 2>/dev/null || true
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
set -m

wait_for_url() {
  local url="$1" service_pid="$2"
  for ((attempt = 0; attempt < 120; attempt++)); do
    if curl --silent --fail --max-time 2 "$url" >/dev/null; then return 0; fi
    if ! kill -0 "$service_pid" 2>/dev/null; then break; fi
    sleep 1
  done
  printf 'Servis hazır değil (%s). Terminaldeki başlatma çıktısını kontrol et.\n' "$url" >&2
  return 1
}

if "$aspire"; then
  (
    exec npx --yes @microsoft/aspire-cli@17.0.0 dashboard run --non-interactive --application-name settlement-desk \
      --frontend-url http://127.0.0.1:18888 --otlp-grpc-url http://127.0.0.1:4317 --otlp-http-url http://127.0.0.1:4318
  ) &
  aspire_pid=$!
  wait_for_url http://127.0.0.1:18888 "$aspire_pid"
fi

if "$integrations"; then
  export APP_INTEGRATION_SOAP_URL=http://127.0.0.1:8081/ws
  export APP_INTEGRATION_BANK_URL=http://127.0.0.1:5080
  (
    exec "$root/backend/mvnw" -f "$root/legacy-soap/pom.xml" spring-boot:run
  ) &
  soap_pid=$!
  (
    export ASPNETCORE_URLS="$APP_INTEGRATION_BANK_URL"
    if "$aspire"; then
      export OTEL_EXPORTER_OTLP_ENDPOINT=http://127.0.0.1:4318
      export OTEL_EXPORTER_OTLP_PROTOCOL=http/protobuf
    fi
    exec dotnet run --project "$root/bank-rest/SettlementDesk.Bank" --no-launch-profile
  ) &
  bank_pid=$!
  wait_for_url "$APP_INTEGRATION_SOAP_URL/settlement.wsdl" "$soap_pid"
  wait_for_url "$APP_INTEGRATION_BANK_URL/health" "$bank_pid"
fi

(
  cd "$root/backend"
  if "$aspire"; then
    export SPRING_PROFILES_ACTIVE="${SPRING_PROFILES_ACTIVE:+$SPRING_PROFILES_ACTIVE,}aspire"
  fi
  exec ./mvnw spring-boot:run "-Dspring-boot.run.arguments=--server.address=127.0.0.1 --server.port=$backend_port"
) &
backend_pid=$!

wait_for_url "http://127.0.0.1:$backend_port/actuator/health" "$backend_pid"

(
  cd "$root/frontend"
  export VITE_BACKEND_URL="http://127.0.0.1:$backend_port"
  exec node node_modules/vite/bin/vite.js --host 127.0.0.1 --port "$frontend_port" --strictPort
) &
frontend_pid=$!

while kill -0 "$backend_pid" 2>/dev/null && kill -0 "$frontend_pid" 2>/dev/null; do
  if "$integrations" && { ! kill -0 "$soap_pid" 2>/dev/null || ! kill -0 "$bank_pid" 2>/dev/null; }; then
    break
  fi
  if "$aspire" && ! kill -0 "$aspire_pid" 2>/dev/null; then break; fi
  sleep 1
done
printf '%s\n' 'Uygulama süreçlerinden biri kapandı. Bu terminaldeki çıktıyı kontrol et.' >&2
exit 1
