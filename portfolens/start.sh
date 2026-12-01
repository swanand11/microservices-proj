#!/usr/bin/env bash
set -Eeuo pipefail

ROOT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
RUN_DIR="$ROOT_DIR/.run"
PID_DIR="$RUN_DIR/pids"
LOG_DIR="$RUN_DIR/logs"
BROKER_CONTAINER="portfolens-demo-rabbitmq"
USE_MANAGED_BROKER=0
mkdir -p "$PID_DIR" "$LOG_DIR"

usage() {
  cat <<'EOF'
Usage: ./start.sh [start|status|logs|stop]

  start   Prepare local dependencies, start RabbitMQ if needed, and launch all services
  status  Show the local processes started by this script
  logs    Follow all service logs
  stop    Stop local app processes started by this script (keeps the RabbitMQ container)
EOF
}

compose_stack_ready() {
  local service container state
  [[ -f "$ROOT_DIR/.env.compose" ]] || return 1
  command -v docker >/dev/null 2>&1 || return 1
  docker info >/dev/null 2>&1 || return 1
  for service in rabbitmq market-data api-gateway analytics workflow-coordinator frontend; do
    container="$(docker compose --env-file "$ROOT_DIR/.env.compose" ps -q "$service" 2>/dev/null)" || return 1
    [[ -n "$container" ]] || return 1
    state="$(docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}' "$container" 2>/dev/null)" || return 1
    [[ "$state" == healthy || "$state" == running ]] || return 1
  done
  curl -fsS --max-time 3 http://localhost:8081/healthz >/dev/null 2>&1 || return 1
  curl -fsS --max-time 3 http://localhost:8000/actuator/health/readiness >/dev/null 2>&1 || return 1
  curl -fsS --max-time 3 http://localhost:8003/actuator/health/readiness >/dev/null 2>&1 || return 1
  return 0
}

port_open() {
  timeout 1 bash -c "</dev/tcp/127.0.0.1/$1" >/dev/null 2>&1
}

has_key() {
  local file="$1" key="$2"
  [[ -f "$file" ]] && grep -Eq "^[[:space:]]*$key[[:space:]]*=[[:space:]]*[^[:space:]#]" "$file"
}

require_env_file() {
  local file="$1"; shift
  local bad=0 key
  if [[ ! -f "$file" ]]; then
    echo "Missing $file. Copy the matching .env.example file and configure it first." >&2
    return 1
  fi
  for key in "$@"; do
    if ! has_key "$file" "$key"; then
      echo "Missing or empty $key in $file" >&2
      bad=1
    fi
  done
  if grep -Eiq '^[[:space:]]*(DATABASE_URL|DB_USER|DB_PASSWORD|JWT_SECRET|MARKET_DATA_SERVICE_KEY|ANALYTICS_SERVICE_KEY)[[:space:]]*=[[:space:]]*(replace-|your-|CHANGE_ME)' "$file"; then
    echo "Replace example placeholder values in $file before starting." >&2
    bad=1
  fi
  return "$bad"
}

pid_alive() {
  local file="$PID_DIR/$1.pid"
  [[ -f "$file" ]] && kill -0 "$(<"$file")" 2>/dev/null
}

show_status() {
  local name
  if compose_stack_ready; then
    echo "Compose stack          healthy (market-data, api-gateway, analytics, workflow-coordinator, frontend, rabbitmq)"
    echo "Compose demo URL       http://localhost:8081"
    return
  fi
  echo "Script-launched local processes:"
  for name in market-data backend analytics workflow-coordinator frontend; do
    if pid_alive "$name"; then
      printf '%-22s running (pid %s)\n' "$name" "$(<"$PID_DIR/$name.pid")"
    else
      printf '%-22s stopped\n' "$name"
    fi
  done
  if port_open 5672; then echo "RabbitMQ               accepting TCP on localhost:5672"; else echo "RabbitMQ               not reachable on localhost:5672"; fi
}

stop_services() {
  local name pid
  if compose_stack_ready; then
    echo "Stopping the healthy PortfoLens Compose stack..."
    docker compose --env-file "$ROOT_DIR/.env.compose" stop
  fi
  for name in frontend workflow-coordinator analytics backend market-data; do
    if [[ -f "$PID_DIR/$name.pid" ]]; then
      pid="$(<"$PID_DIR/$name.pid")"
      if kill -0 "$pid" 2>/dev/null; then
        echo "Stopping $name..."
        kill -TERM -- "-$pid" 2>/dev/null || kill -TERM "$pid" 2>/dev/null || true
        for _ in {1..20}; do kill -0 "$pid" 2>/dev/null || break; sleep 0.25; done
        kill -KILL -- "-$pid" 2>/dev/null || true
      fi
      rm -f "$PID_DIR/$name.pid"
    fi
  done
  echo "App services stopped. RabbitMQ and its data are left running."
}

start_process() {
  local name="$1" workdir="$2"; shift 2
  local pidfile="$PID_DIR/$name.pid" logfile="$LOG_DIR/$name.log"
  if pid_alive "$name"; then
    echo "$name already running (pid $(<"$pidfile")); leaving it in place."
    return
  fi
  rm -f "$pidfile"
  echo "Starting $name (log: .run/logs/$name.log)"
  setsid --wait bash -c 'cd "$1"; shift; exec "$@"' _ "$workdir" "$@" >>"$logfile" 2>&1 </dev/null &
  echo "$!" >"$pidfile"
}

health_wait() {
  local name="$1" url="$2" attempts="${3:-90}"
  for _ in $(seq 1 "$attempts"); do
    if curl -fsS --max-time 2 "$url" >/dev/null 2>&1; then
      echo "Ready: $name ($url)"
      return 0
    fi
    sleep 2
    if ! pid_alive "$name"; then
      echo "$name exited before becoming ready. Recent log output:" >&2
      tail -n 50 "$LOG_DIR/$name.log" >&2 || true
      return 1
    fi
  done
  echo "$name did not become ready at $url. Recent log output:" >&2
  tail -n 50 "$LOG_DIR/$name.log" >&2 || true
  return 1
}

start_broker_if_needed() {
  if port_open 5672; then
    echo "RabbitMQ is already accepting connections on localhost:5672; using it."
    return
  fi
  command -v docker >/dev/null 2>&1 || { echo "Docker is needed to start the local RabbitMQ broker." >&2; return 1; }
  docker info >/dev/null 2>&1 || { echo "Docker daemon is unavailable. Start Docker Desktop/Engine, then retry." >&2; return 1; }
  if docker container inspect "$BROKER_CONTAINER" >/dev/null 2>&1; then
    if [[ ! -s "$RUN_DIR/rabbitmq-password" ]]; then
      echo "Found $BROKER_CONTAINER but its local password file is missing. Leave it untouched and start/configure RabbitMQ yourself on port 5672." >&2
      return 1
    fi
    docker start "$BROKER_CONTAINER" >/dev/null
    USE_MANAGED_BROKER=1
  else
    command -v openssl >/dev/null 2>&1 || { echo "openssl is required to create a private local RabbitMQ password." >&2; return 1; }
    umask 077
    openssl rand -hex 24 >"$RUN_DIR/rabbitmq-password"
    chmod 600 "$RUN_DIR/rabbitmq-password"
    local broker_password
    broker_password="$(<"$RUN_DIR/rabbitmq-password")"
    docker run -d --name "$BROKER_CONTAINER" --restart unless-stopped \
      -p 5672:5672 -p 15672:15672 \
      -e RABBITMQ_DEFAULT_USER=portfolens \
      -e "RABBITMQ_DEFAULT_PASS=$broker_password" \
      rabbitmq:3.13-management >/dev/null
    USE_MANAGED_BROKER=1
  fi
  for _ in {1..60}; do
    if port_open 5672; then
      echo "Started RabbitMQ in Docker (management UI: http://localhost:15672)."
      return
    fi
    sleep 2
  done
  echo "RabbitMQ container did not open port 5672. Check: docker logs $BROKER_CONTAINER" >&2
  return 1
}

run_start() {
  local missing=0
  command -v java >/dev/null 2>&1 || { echo "Install Java 21 first." >&2; missing=1; }
  command -v mvn >/dev/null 2>&1 || { echo "Install Maven first." >&2; missing=1; }
  command -v python3 >/dev/null 2>&1 || { echo "Install Python 3 first." >&2; missing=1; }
  command -v npm >/dev/null 2>&1 || { echo "Install Node.js/npm first." >&2; missing=1; }
  command -v curl >/dev/null 2>&1 || { echo "Install curl first." >&2; missing=1; }
  (( missing == 0 )) || return 1

  require_env_file "$ROOT_DIR/backend/.env" DATABASE_URL DB_USER DB_PASSWORD JWT_SECRET MARKET_DATA_SERVICE_KEY ANALYTICS_SERVICE_KEY || return 1
  require_env_file "$ROOT_DIR/analytics-service/.env" DATABASE_URL DB_USER DB_PASSWORD ANALYTICS_SERVICE_KEY MARKET_DATA_SERVICE_KEY || return 1
  require_env_file "$ROOT_DIR/market-data-service/.env" MARKET_DATA_SERVICE_KEY || return 1
  require_env_file "$ROOT_DIR/workflow-coordinator-service/.env" DATABASE_URL DB_USER DB_PASSWORD JWT_SECRET WORKFLOW_SERVER_PORT PORTFOLIO_SERVICE_URL || return 1

  if compose_stack_ready; then
    echo "A complete PortfoLens Compose stack is already running and healthy; reusing it."
    echo "Demo URL: http://localhost:8081"
    echo "Vite development URL, if it is running: http://localhost:5173"
    echo "Compose logs: docker compose --env-file .env.compose logs -f"
    return 0
  fi

  for port in 8000 8001 8002 8003 5173; do
    if port_open "$port"; then
      echo "Port $port is already in use; stop the existing process or edit the app's port/proxy settings." >&2
      return 1
    fi
  done

  start_broker_if_needed || return 1

  local py="$ROOT_DIR/market-data-service/.venv/bin/python"
  if [[ ! -x "$py" ]] || ! "$py" -c 'import fastapi, uvicorn, dotenv' >/dev/null 2>&1; then
    echo "Preparing market-data Python environment..."
    python3 -m venv "$ROOT_DIR/market-data-service/.venv"
    "$ROOT_DIR/market-data-service/.venv/bin/pip" install -r "$ROOT_DIR/market-data-service/requirements.txt"
  fi
  if [[ ! -d "$ROOT_DIR/frontend/node_modules" ]]; then
    echo "Installing frontend dependencies..."
    (cd "$ROOT_DIR/frontend" && npm install)
  fi

  local rabbit_user="" rabbit_pass=""
  if (( USE_MANAGED_BROKER )) && [[ -s "$RUN_DIR/rabbitmq-password" ]]; then
    rabbit_user=portfolens
    rabbit_pass="$(<"$RUN_DIR/rabbitmq-password")"
  fi

  start_process market-data "$ROOT_DIR/market-data-service" env PORTFOLENS_DEMO_MODE=true "$py" -m uvicorn app.main:app --host 127.0.0.1 --port 8001
  health_wait market-data http://localhost:8001/api/market/health 45 || return 1

  echo "Seeding deterministic synthetic market history for the analytics demo..."
  (cd "$ROOT_DIR/market-data-service" && PORTFOLENS_DEMO_MODE=true "$py" scripts/seed_synthetic_demo.py)

  local -a broker_env=()
  if [[ -n "$rabbit_user" ]]; then
    broker_env=("RABBITMQ_HOST=localhost" "RABBITMQ_PORT=5672" "RABBITMQ_USERNAME=$rabbit_user" "RABBITMQ_PASSWORD=$rabbit_pass")
  fi
  start_process backend "$ROOT_DIR/backend" env SERVER_PORT=8000 PORTFOLENS_DEMO_MODE=true "${broker_env[@]}" mvn spring-boot:run
  health_wait backend http://localhost:8000/actuator/health/readiness 90 || return 1

  start_process analytics "$ROOT_DIR/analytics-service" env "${broker_env[@]}" mvn spring-boot:run
  health_wait analytics http://localhost:8002/actuator/health/readiness 90 || return 1

  start_process workflow-coordinator "$ROOT_DIR/workflow-coordinator-service" env "${broker_env[@]}" mvn spring-boot:run
  health_wait workflow-coordinator http://localhost:8003/actuator/health/readiness 90 || return 1

  start_process frontend "$ROOT_DIR/frontend" npm run dev -- --host 127.0.0.1
  health_wait frontend http://localhost:5173/ 45 || return 1

  cat <<'EOF'

PortfoLens demo is ready: http://localhost:5173
Service logs: ./start.sh logs
Status:       ./start.sh status
Stop apps:    ./start.sh stop
EOF
}

case "${1:-start}" in
  start) run_start ;;
  status) show_status ;;
  logs)
    if compose_stack_ready; then
      docker compose --env-file "$ROOT_DIR/.env.compose" logs -f
    else
      tail -n 100 -F "$LOG_DIR"/*.log
    fi
    ;;
  stop) stop_services ;;
  -h|--help|help) usage ;;
  *) usage >&2; exit 2 ;;
esac
