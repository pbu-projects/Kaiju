#!/usr/bin/env bash
set -euo pipefail

# ------------------------------------------------------------------------------
# Run Kaiju Gradle tests against an external server (such as kaiju:latest).
#
# Quickest run (default: disposable PostGIS on :5433 + disposable kaiju:latest
# on :8081, torn down automatically on exit, never touches volunteer_db):
#
#   ./gradlew dockerBuildNative -x internalStartTestResourcesService -x verifyAuthentikAvailable
#   ./scripts/run-external-tests.sh --tests ApiClientSpec -- --rerun-tasks
#
# Or point at an already-running server + database with --reuse:
#
#   ./scripts/run-external-tests.sh --reuse --tests ApiClientSpec -- --rerun-tasks
# ------------------------------------------------------------------------------

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"

TARGET_URL="http://localhost:8080"
URL_EXPLICIT=false
DB_URL="jdbc:postgresql://localhost:5432/volunteer_monster"
DB_URL_EXPLICIT=false
DB_USER=""
DB_PASS=""
GRADLE_TASK="offlineTest"
MAX_FORKS="1"

FRESH_DB=true
START_SERVER=true
DB_PORT="5433"
SERVER_PORT="8081"
SERVER_IMAGE="kaiju:latest"
POSTGIS_IMAGE="postgis/postgis:15-3.5"

TEST_PATTERNS=()
EXTRA_GRADLE_ARGS=()

DB_CONTAINER=""
APP_CONTAINER=""

usage() {
  cat <<'EOF'
Run Kaiju Gradle tests against an external server (such as the compiled native Docker image).

Usage:
  scripts/run-external-tests.sh [options] [-- extra-gradle-args...]

Lifecycle Helpers (fresh disposable DB + server are ON by default):
  --fresh                Use a disposable PostGIS + disposable native Docker container (default)
  --reuse                Reuse an already-running DB (:5432) and server (:8080) instead of starting fresh containers
  --reuse-db             Reuse an already-running DB instead of starting a disposable PostGIS container
  --reuse-server         Reuse an already-running server instead of starting a disposable native Docker container
  --fresh-db             Explicitly enable disposable PostGIS container (default)
  --start-server         Explicitly enable disposable native Docker container (default)
  --db-port <port>       Host port for disposable PostGIS container (default: 5433)
  --port <port>          Host port for disposable server container (default: 8081)
  --image <image>        Docker image for disposable server container (default: kaiju:latest)

Connection & Gradle Options:
  --url <url>            Base URL of the running server (default: http://localhost:8080, or http://localhost:<port> with --start-server)
  --db-url <jdbc-url>    Shared Postgres JDBC URL (default: jdbc:postgresql://localhost:5432/volunteer_monster, or port <db-port> with --fresh-db)
                         Pass empty string "" to leave Testcontainers enabled.
  --db-user <user>       Postgres username (default: $DB_USERNAME or jimmy)
  --db-pass <pass>       Postgres password (default: $DB_PASSWORD or changeme)
  --task <task>          Gradle test task to run (default: offlineTest)
  --forks <n>            Gradle maxParallelForks (default: 1 for safe shared-DB runs)
  --tests <pattern>      Gradle --tests filter (can be passed multiple times)
  -h, --help             Show this help message

Examples:
  # Default self-contained run (fresh PostGIS on :5433 + fresh kaiju:latest on :8081)
  scripts/run-external-tests.sh --tests ApiClientSpec -- --rerun-tasks

  # Point at already-running kaiju:latest on :8080 and local Postgres on :5432
  scripts/run-external-tests.sh --reuse --tests ApiClientSpec -- --rerun-tasks
EOF
}

cleanup() {
  if [[ -n "${APP_CONTAINER}" ]]; then
    echo "Stopping disposable server container: ${APP_CONTAINER}"
    docker rm -f "${APP_CONTAINER}" >/dev/null 2>&1 || true
  fi
  if [[ -n "${DB_CONTAINER}" ]]; then
    echo "Stopping disposable PostGIS container: ${DB_CONTAINER}"
    docker rm -f "${DB_CONTAINER}" >/dev/null 2>&1 || true
  fi
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --fresh)
      FRESH_DB=true
      START_SERVER=true
      shift
      ;;
    --reuse)
      FRESH_DB=false
      START_SERVER=false
      shift
      ;;
    --reuse-db)
      FRESH_DB=false
      shift
      ;;
    --reuse-server)
      START_SERVER=false
      shift
      ;;
    --fresh-db)
      FRESH_DB=true
      shift
      ;;
    --start-server)
      START_SERVER=true
      shift
      ;;
    --db-port)
      DB_PORT="$2"
      shift 2
      ;;
    --port)
      SERVER_PORT="$2"
      shift 2
      ;;
    --image)
      SERVER_IMAGE="$2"
      shift 2
      ;;
    --url)
      TARGET_URL="$2"
      URL_EXPLICIT=true
      shift 2
      ;;
    --db-url)
      DB_URL="$2"
      DB_URL_EXPLICIT=true
      shift 2
      ;;
    --db-user)
      DB_USER="$2"
      shift 2
      ;;
    --db-pass)
      DB_PASS="$2"
      shift 2
      ;;
    --task)
      GRADLE_TASK="$2"
      shift 2
      ;;
    --forks)
      MAX_FORKS="$2"
      shift 2
      ;;
    --tests)
      TEST_PATTERNS+=("$2")
      shift 2
      ;;
    --)
      shift
      EXTRA_GRADLE_ARGS+=("$@")
      break
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "Unknown option: $1" >&2
      echo >&2
      usage >&2
      exit 1
      ;;
  esac
done

trap cleanup EXIT INT TERM

RESOLVED_DB_USER="${DB_USER:-${DB_USERNAME:-jimmy}}"
RESOLVED_DB_PASS="${DB_PASS:-${DB_PASSWORD:-changeme}}"

if [[ "${FRESH_DB}" == "true" ]]; then
  if [[ "${DB_URL_EXPLICIT}" == "false" ]]; then
    DB_URL="jdbc:postgresql://localhost:${DB_PORT}/volunteer_monster"
  fi
  DB_CONTAINER="kaiju-test-db-$$"
  echo "Starting disposable PostGIS (${POSTGIS_IMAGE}) on localhost:${DB_PORT}..."
  docker run -d --rm \
    --name "${DB_CONTAINER}" \
    -p "${DB_PORT}:5432" \
    -e "POSTGRES_DB=volunteer_monster" \
    -e "POSTGRES_USER=${RESOLVED_DB_USER}" \
    -e "POSTGRES_PASSWORD=${RESOLVED_DB_PASS}" \
    "${POSTGIS_IMAGE}" >/dev/null

  echo -n "Waiting for PostGIS to become ready"
  for _ in $(seq 1 60); do
    if docker exec "${DB_CONTAINER}" pg_isready -h 127.0.0.1 -d volunteer_monster -U "${RESOLVED_DB_USER}" >/dev/null 2>&1; then
      echo " ready."
      break
    fi
    echo -n "."
    sleep 1
  done
  if ! docker exec "${DB_CONTAINER}" pg_isready -h 127.0.0.1 -d volunteer_monster -U "${RESOLVED_DB_USER}" >/dev/null 2>&1; then
    echo " timed out!" >&2
    docker logs "${DB_CONTAINER}" >&2 || true
    exit 1
  fi
fi

if [[ "${START_SERVER}" == "true" ]]; then
  if [[ "${URL_EXPLICIT}" == "false" ]]; then
    TARGET_URL="http://localhost:${SERVER_PORT}"
  fi
  APP_CONTAINER="kaiju-test-app-$$"

  # On a fresh empty DB, let the Gradle test JVM run Flyway (db/migration + db/seed)
  # so versions 01..35 including seed files 02..09 and 15 apply in exact order.
  FLYWAY_ENV_ARGS=()
  if [[ "${FRESH_DB}" == "true" ]]; then
    FLYWAY_ENV_ARGS+=(-e "FLYWAY_DATASOURCES_DEFAULT_ENABLED=false")
  else
    FLYWAY_ENV_ARGS+=(-e "FLYWAY_DATASOURCES_DEFAULT_VALIDATE_ON_MIGRATE=false")
  fi

  echo "Starting disposable server (${SERVER_IMAGE}) on localhost:${SERVER_PORT}..."
  docker run -d --rm --network host \
    --name "${APP_CONTAINER}" \
    -e "MICRONAUT_SERVER_PORT=${SERVER_PORT}" \
    -e "DATASOURCES_DEFAULT_URL=${DB_URL}" \
    -e "DB_USERNAME=${RESOLVED_DB_USER}" \
    -e "DB_PASSWORD=${RESOLVED_DB_PASS}" \
    "${FLYWAY_ENV_ARGS[@]}" \
    -e "MICRONAUT_SECURITY_ENABLED=true" \
    -e "MICRONAUT_SECURITY_OAUTH2_ENABLED=false" \
    -e "MICRONAUT_SECURITY_TOKEN_JWT_ENABLED=true" \
    -e "MICRONAUT_SECURITY_TOKEN_JWT_SIGNATURES_SECRET_GENERATOR_SECRET=pleaseChangeThisSecretForANewOne32Bits" \
    -e "OAUTH_ISSUER=http://localhost:9000/application/o/kaiju/" \
    -e "KAIJU_ALLOW_IDP_ELEVATED_ROLES=true" \
    -e "KAIJU_NOTIFICATIONS_ENABLED=false" \
    -e "KAIJU_MODERATION_SCHEDULER_ENABLED=false" \
    -e "KAIJU_SIGNUP_RATE_LIMIT_BOOKING_MAX_REQUESTS=1000" \
    -e "KAIJU_SIGNUP_RATE_LIMIT_MANAGE_MAX_REQUESTS=1000" \
    -e "KAIJU_SIGNUP_RATE_LIMIT_RESEND_MAX_REQUESTS=1000" \
    -e "KAIJU_MODERATION_CONTACT_RATE_LIMIT_MAX_REQUESTS=1000" \
    "${SERVER_IMAGE}" >/dev/null

  echo -n "Waiting for ${TARGET_URL}/health"
  HEALTH_READY=false
  for _ in $(seq 1 30); do
    if curl -fsS "${TARGET_URL}/health" >/dev/null 2>&1; then
      echo " ready."
      HEALTH_READY=true
      break
    fi
    if ! docker ps -q --filter "name=^/${APP_CONTAINER}$" | grep -q .; then
      echo " container exited!" >&2
      break
    fi
    echo -n "."
    sleep 1
  done
  if [[ "${HEALTH_READY}" != "true" ]]; then
    echo " server failed to start!" >&2
    docker logs "${APP_CONTAINER}" >&2 || true
    exit 1
  fi
fi

export KAIJU_TEST_BASE_URL="${TARGET_URL}"

GRADLE_CMD=(
  "${REPO_ROOT}/gradlew"
  "${GRADLE_TASK}"
  "-Dkaiju.test.base-url=${TARGET_URL}"
  "-Dkaiju.test.max-parallel-forks=${MAX_FORKS}"
)

if [[ -n "${DB_URL}" ]]; then
  export DATASOURCES_DEFAULT_URL="${DB_URL}"
  export DATASOURCES_DEFAULT_DRIVER_CLASS_NAME="org.postgresql.Driver"
  export DATASOURCES_DEFAULT_USERNAME="${RESOLVED_DB_USER}"
  export DATASOURCES_DEFAULT_PASSWORD="${RESOLVED_DB_PASS}"
  GRADLE_CMD+=(
    "-Ddatasources.default.url=${DB_URL}"
    "-Ddatasources.default.driver-class-name=org.postgresql.Driver"
    "-Ddatasources.default.username=${RESOLVED_DB_USER}"
    "-Ddatasources.default.password=${RESOLVED_DB_PASS}"
  )
fi

for pattern in "${TEST_PATTERNS[@]}"; do
  GRADLE_CMD+=("--tests" "${pattern}")
done

if [[ ${#EXTRA_GRADLE_ARGS[@]} -gt 0 ]]; then
  GRADLE_CMD+=("${EXTRA_GRADLE_ARGS[@]}")
fi

echo "Target URL : ${TARGET_URL}"
if [[ -n "${DB_URL}" ]]; then
  echo "Database   : ${DB_URL} (user: ${RESOLVED_DB_USER})"
fi
echo "Running    : ${GRADLE_CMD[*]}"

cd "${REPO_ROOT}"
"${GRADLE_CMD[@]}"
