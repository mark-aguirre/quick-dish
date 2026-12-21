#!/usr/bin/env bash
#
# QuickDish Docker deployment.
#
# Brings up one Compose profile in the order the deployment runbook requires:
# private dependencies first, then the API (which applies its Flyway
# migrations on boot), then the web apps, and Caddy last.
#
# Rollback is a manual procedure: see docs/runbooks/deployment.md.

# cd /home/koi/quick-dish && git pull --ff-only && docker compose --profile production --env-file .env up -d --build --no-deps customer-web

set -Eeuo pipefail

readonly SCRIPT_NAME=${0##*/}
readonly REPO_ROOT=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)

PROFILE=production
ENV_FILE=.env
# Where secrets come from: auto (Infisical when its config file exists, else
# the env file), infisical, or env-file.
SECRETS_SOURCE=auto
INFISICAL_CONFIG=${QUICKDISH_INFISICAL_CONFIG:-/etc/quickdish/infisical.env}
ORIGINAL_ARGUMENTS=("$@")
DO_BUILD=1
DO_PULL=0
ASSUME_YES=0
ACTION=deploy
WAIT_TIMEOUT=600
LOGS_SERVICE=
# Which images to rebuild: all, frontend (both web apps) or backend (the API).
BUILD_SCOPE=all

# Startup stages per profile, in order. Each stage is one `compose up --wait`.
PRODUCTION_STAGES=("postgres storage" "api" "customer-web staff-web" "caddy")
E2E_STAGES=("postgres-e2e storage-e2e" "api-e2e" "customer-e2e staff-e2e" "caddy-e2e")

# Production values that have no safe default: the stack must not start without them.
readonly REQUIRED_PRODUCTION_KEYS=(
  DOMAIN
  POSTGRES_PASSWORD
  QUICKDISH_CREDENTIAL_MASTER_KEY
  QUICKDISH_JWT_SECRET
  QUICKDISH_STAFF_SESSION_SECRET
  QUICKDISH_STORAGE_ACCESS_KEY
  QUICKDISH_STORAGE_SECRET_KEY
  QUICKDISH_PAYMENT_ENVIRONMENT
  QUICKDISH_STAFF_BASE_URL
  QUICKDISH_MAIL_SENDER
  QUICKDISH_MAIL_FROM
)

usage() {
  cat <<USAGE
Usage: ${SCRIPT_NAME} [options]

Options:
  -p, --profile <production|e2e>  Compose profile to deploy (default: production).
  -e, --env-file <path>           Compose env file (default: .env).
      --secrets <source>          auto, infisical or env-file (default: auto, which uses
                                  Infisical when ${INFISICAL_CONFIG} exists).
      --no-build                  Deploy the images already present; skip the build.
      --pull                      Pull newer base images while building.
      --only <all|frontend|backend>  Rebuild only the web apps or only the API (default: all).
                                  Containers whose image did not change are left running.
      --frontend                  Shortcut for --only frontend.
      --backend                   Shortcut for --only backend.
      --wait-timeout <seconds>    Per-stage readiness timeout (default: ${WAIT_TIMEOUT}).
  -y, --yes                       Do not ask for confirmation before a production deploy.
      --status                    Show the stack's current state and exit.
      --logs <service>            Follow one service's logs and exit.
      --down                      Stop and remove the stack's containers. Volumes are kept.
  -h, --help                      Show this help.

Examples:
  ${SCRIPT_NAME}                        # build and deploy the production profile
  ${SCRIPT_NAME} -p e2e                 # build and deploy the local e2e stack
  ${SCRIPT_NAME} -p e2e --status        # show what the local e2e stack is running
  ${SCRIPT_NAME} -p e2e --logs staff-e2e  # follow one service's logs
  ${SCRIPT_NAME} -p production --down   # stop production, keep the data volumes

Rollback: docs/runbooks/deployment.md. This script never deletes volumes and
never restores a backup.
USAGE
}

log()  { printf '\n==> %s\n' "$*"; }
info() { printf '    %s\n' "$*"; }
warn() { printf '    warning: %s\n' "$*" >&2; }
die()  { printf '\nerror: %s\n' "$*" >&2; exit 1; }

parse_arguments() {
  while [ $# -gt 0 ]; do
    case $1 in
      -p|--profile)
        [ $# -ge 2 ] || die "$1 needs a value"
        PROFILE=$2
        shift 2
        ;;
      -e|--env-file)
        [ $# -ge 2 ] || die "$1 needs a value"
        ENV_FILE=$2
        shift 2
        ;;
      --secrets)
        [ $# -ge 2 ] || die "$1 needs a value"
        SECRETS_SOURCE=$2
        shift 2
        ;;
      --no-build) DO_BUILD=0; shift ;;
      --pull) DO_PULL=1; shift ;;
      --only)
        [ $# -ge 2 ] || die "$1 needs a value"
        BUILD_SCOPE=$2
        shift 2
        ;;
      --frontend) BUILD_SCOPE=frontend; shift ;;
      --backend) BUILD_SCOPE=backend; shift ;;
      --wait-timeout)
        [ $# -ge 2 ] || die "$1 needs a value"
        WAIT_TIMEOUT=$2
        shift 2
        ;;
      -y|--yes) ASSUME_YES=1; shift ;;
      --status) ACTION=status; shift ;;
      --down) ACTION=down; shift ;;
      --logs)
        [ $# -ge 2 ] || die "$1 needs a service name"
        ACTION=logs
        LOGS_SERVICE=$2
        shift 2
        ;;
      -h|--help) usage; exit 0 ;;
      *) die "unknown option: $1 (try --help)" ;;
    esac
  done

  case $PROFILE in
    production|e2e) ;;
    *) die "unknown profile: ${PROFILE} (expected production or e2e)" ;;
  esac

  case $BUILD_SCOPE in
    all|frontend|backend) ;;
    *) die "unknown --only value: ${BUILD_SCOPE} (expected all, frontend or backend)" ;;
  esac

  case $WAIT_TIMEOUT in
    ''|*[!0-9]*) die "--wait-timeout must be a whole number of seconds" ;;
  esac

  case $SECRETS_SOURCE in
    auto) [ -f "$INFISICAL_CONFIG" ] && SECRETS_SOURCE=infisical || SECRETS_SOURCE=env-file ;;
    infisical|env-file) ;;
    *) die "unknown secrets source: ${SECRETS_SOURCE} (expected auto, infisical or env-file)" ;;
  esac
}

# Reads one key from the Infisical config file without sourcing it.
infisical_config_value() {
  local key=$1 line
  line=$(grep -E "^[[:space:]]*${key}=" -- "$INFISICAL_CONFIG" | tail -n 1 || true)
  line=${line#*=}
  line=${line%$'\r'}
  line=${line%\"} ; line=${line#\"}
  printf '%s' "$line"
}

# Re-runs this script under `infisical run`, which exports the project's
# secrets as environment variables. Compose and config_value both prefer
# exported variables, so nothing else needs to know where they came from.
# The client secret travels in the environment, never on a command line.
load_infisical_secrets() {
  local domain project environment client_id client_secret token mode key
  [ -z "${QUICKDISH_SECRETS_FROM_INFISICAL-}" ] || return 0

  command -v infisical >/dev/null 2>&1 || die "the infisical CLI is not on PATH"
  [ -f "$INFISICAL_CONFIG" ] || die "Infisical config '${INFISICAL_CONFIG}' not found"
  mode=$(stat -c '%a' -- "$INFISICAL_CONFIG")
  case $mode in
    600|400) ;;
    *) die "${INFISICAL_CONFIG} has mode ${mode}; it holds a client secret, so chmod 600 it" ;;
  esac

  for key in INFISICAL_DOMAIN INFISICAL_PROJECT_ID INFISICAL_ENVIRONMENT INFISICAL_CLIENT_ID INFISICAL_CLIENT_SECRET; do
    [ -n "$(infisical_config_value "$key")" ] || die "${key} is missing from ${INFISICAL_CONFIG}"
  done
  domain=$(infisical_config_value INFISICAL_DOMAIN)
  project=$(infisical_config_value INFISICAL_PROJECT_ID)
  environment=$(infisical_config_value INFISICAL_ENVIRONMENT)
  client_id=$(infisical_config_value INFISICAL_CLIENT_ID)
  client_secret=$(infisical_config_value INFISICAL_CLIENT_SECRET)

  token=$(INFISICAL_DISABLE_TELEMETRY=1 \
    INFISICAL_UNIVERSAL_AUTH_CLIENT_ID=$client_id \
    INFISICAL_UNIVERSAL_AUTH_CLIENT_SECRET=$client_secret \
    infisical login --method=universal-auth --domain "$domain" --silent --plain) ||
    die "Infisical login failed for ${domain}; check the machine identity in ${INFISICAL_CONFIG}"
  [ -n "$token" ] || die "Infisical login returned no token"

  info "secrets:            Infisical ${domain} (project ${project}, env ${environment})"
  export QUICKDISH_SECRETS_FROM_INFISICAL=1 INFISICAL_DISABLE_TELEMETRY=1
  # --expand=false keeps a literal '$' in a secret from being interpolated.
  INFISICAL_TOKEN=$token exec infisical run --domain "$domain" --projectId "$project" \
    --env "$environment" --expand=false --silent -- \
    bash "${REPO_ROOT}/scripts/${SCRIPT_NAME}" "${ORIGINAL_ARGUMENTS[@]}"
}

# Reads a key from the env file without sourcing it, so the file can never
# execute anything. An exported shell variable wins, matching Compose.
env_file_value() {
  local key=$1 line
  [ "$SECRETS_SOURCE" = env-file ] || return 0
  [ -f "$ENV_FILE" ] || return 0
  line=$(grep -E "^[[:space:]]*${key}=" -- "$ENV_FILE" | tail -n 1 || true)
  [ -n "$line" ] || return 0
  line=${line#*=}
  line=${line%$'\r'}
  line=${line%\"} ; line=${line#\"}
  line=${line%\'} ; line=${line#\'}
  printf '%s' "$line"
}

config_value() {
  local key=$1 exported=${!1-}
  if [ -n "$exported" ]; then
    printf '%s' "$exported"
  else
    env_file_value "$key"
  fi
}

compose() {
  local -a arguments=(docker compose --profile "$PROFILE")
  if [ "$SECRETS_SOURCE" = infisical ]; then
    # Without an explicit file Compose would silently read ./.env as well.
    arguments+=(--env-file /dev/null)
  elif [ -f "$ENV_FILE" ]; then
    arguments+=(--env-file "$ENV_FILE")
  fi
  "${arguments[@]}" "$@"
}

check_tooling() {
  command -v docker >/dev/null 2>&1 || die "docker is not on PATH"
  docker compose version >/dev/null 2>&1 || die "docker compose v2 is not available"
  docker info >/dev/null 2>&1 || die "the Docker daemon is not reachable"
  [ -f "${REPO_ROOT}/compose.yaml" ] || die "compose.yaml not found in ${REPO_ROOT}"
}

check_production_configuration() {
  local key value missing=() domain tls_config quickdish_profile payment_environment mail_sender staff_base_url

  for key in "${REQUIRED_PRODUCTION_KEYS[@]}"; do
    value=$(config_value "$key")
    [ -n "$value" ] || missing+=("$key")
  done
  if [ ${#missing[@]} -gt 0 ]; then
    die "these production values are empty or unset: ${missing[*]}
    Set them in $([ "$SECRETS_SOURCE" = infisical ] && printf 'the Infisical project' || printf '%s (see .env.example)' "$ENV_FILE") or export them before deploying."
  fi

  domain=$(config_value DOMAIN)
  case $domain in
    example.com|localhost|*.localtest.me|localtest.me)
      die "DOMAIN is still the placeholder '${domain}'; a production deploy needs the real public domain"
      ;;
  esac

  payment_environment=$(config_value QUICKDISH_PAYMENT_ENVIRONMENT)
  case $payment_environment in
    TEST|LIVE) ;;
    *) die "QUICKDISH_PAYMENT_ENVIRONMENT must be TEST or LIVE, not '${payment_environment}'" ;;
  esac

  # The API refuses these too, but failing here means the operator reads it before a container restarts. The two
  # delivering senders need different things: smtp a submission host, resend an API key. Neither reads the other's
  # settings, so each is required only in its own mode.
  mail_sender=$(config_value QUICKDISH_MAIL_SENDER)
  case $mail_sender in
    smtp)
      [ -n "$(config_value QUICKDISH_MAIL_HOST)" ] ||
        die "QUICKDISH_MAIL_SENDER is smtp, so QUICKDISH_MAIL_HOST is required; set the submission host (see .env.example) or use QUICKDISH_MAIL_SENDER=resend"
      ;;
    resend)
      [ -n "$(config_value QUICKDISH_MAIL_RESEND_API_KEY)" ] ||
        die "QUICKDISH_MAIL_SENDER is resend, so QUICKDISH_MAIL_RESEND_API_KEY is required; put the key in $([ "$SECRETS_SOURCE" = infisical ] && printf 'the Infisical project' || printf '%s' "$ENV_FILE") and deploy again"
      ;;
    log|capture) die "QUICKDISH_MAIL_SENDER is '${mail_sender}', which delivers no mail; production needs smtp or resend so staff invitations and password resets actually arrive" ;;
    *) die "QUICKDISH_MAIL_SENDER must be smtp or resend in production, not '${mail_sender}'" ;;
  esac

  staff_base_url=$(config_value QUICKDISH_STAFF_BASE_URL)
  case $staff_base_url in
    https://*) ;;
    *) die "QUICKDISH_STAFF_BASE_URL must be an https URL; invitation and password-reset links point at it" ;;
  esac

  for key in QUICKDISH_JWT_SECRET QUICKDISH_STAFF_SESSION_SECRET; do
    value=$(config_value "$key")
    [ ${#value} -ge 32 ] || die "${key} is shorter than 32 characters; generate one with 'openssl rand -base64 32'"
  done

  value=$(config_value QUICKDISH_CREDENTIAL_MASTER_KEY)
  [[ $value =~ ^[0-9]+: ]] || die "QUICKDISH_CREDENTIAL_MASTER_KEY must start with a version prefix, e.g. '1:<base64>'"

  if [ "$(config_value QUICKDISH_JWT_SECRET)" = "$(config_value QUICKDISH_STAFF_SESSION_SECRET)" ]; then
    die "QUICKDISH_STAFF_SESSION_SECRET must differ from QUICKDISH_JWT_SECRET"
  fi

  # The internal-CA TLS policy must never face the public internet.
  tls_config=$(config_value CADDY_TLS_CONFIG)
  case $tls_config in
    ''|tls.production.conf) ;;
    *local-e2e*) die "CADDY_TLS_CONFIG is '${tls_config}'; the local internal-CA policy must not be mounted in production" ;;
    *) warn "CADDY_TLS_CONFIG is '${tls_config}' instead of tls.production.conf" ;;
  esac

  # local-e2e relaxes checkout-redirect and test-route rules; it cannot coexist with production.
  quickdish_profile=$(config_value QUICKDISH_PROFILE)
  case $quickdish_profile in
    *local-e2e*) die "QUICKDISH_PROFILE is '${quickdish_profile}'; the API refuses local-e2e together with production" ;;
  esac

  if [ -n "$(config_value QUICKDISH_OPERATOR_KEY)" ]; then
    warn "QUICKDISH_OPERATOR_KEY is set, so the internal provisioning API is enabled. Keep it off the public proxy and unset it after maintenance."
  fi

  info "domain:             ${domain}"
  info "payment mode:       ${payment_environment}"
  info "mail sender:        ${mail_sender}"
  info "staff console:      ${staff_base_url}"
}

confirm_production() {
  local domain reply
  if [ "$ASSUME_YES" -eq 1 ]; then
    return 0
  fi
  [ -t 0 ] || die "a production deploy needs confirmation; re-run with --yes in a non-interactive shell"

  domain=$(config_value DOMAIN)
  cat <<NOTICE

This deploys the production profile to ${domain}.
Before continuing, confirm that you have:
  - run the release gate from a clean commit (README 'Release checks'),
  - a verified PostgreSQL and object-storage backup (docs/runbooks/backup-restore.md),
  - public DNS for order.${domain}, ${domain} (staff), app.${domain} and api.${domain} pointing here,
  - inbound TCP 443 open for the ACME TLS-ALPN challenge.
NOTICE
  printf '\nType "deploy" to continue: '
  read -r reply
  [ "$reply" = "deploy" ] || die "aborted by operator"
}

record_release() {
  local commit tree_state
  if git -C "$REPO_ROOT" rev-parse --git-dir >/dev/null 2>&1; then
    commit=$(git -C "$REPO_ROOT" rev-parse HEAD)
    if [ -n "$(git -C "$REPO_ROOT" status --porcelain)" ]; then
      tree_state="dirty working tree"
      if [ "$PROFILE" = production ]; then
        warn "deploying a dirty working tree; production images should come from a clean commit"
      fi
    else
      tree_state=clean
    fi
    info "commit:             ${commit} (${tree_state})"
  fi
  info "profile:            ${PROFILE}"
  if [ "$SECRETS_SOURCE" = infisical ]; then
    info "secrets source:     Infisical"
  else
    info "env file:           $([ -f "$ENV_FILE" ] && printf '%s' "$ENV_FILE" || printf 'none (Compose defaults)')"
  fi
  info "deployed at:        $(date -u '+%Y-%m-%dT%H:%M:%SZ')"
}

# The runbook asks for the deployed image identity to be recorded alongside the commit.
report_images() {
  log "Deployed images"
  compose images
}

build_images() {
  local -a arguments=(build)
  if [ "$DO_PULL" -eq 1 ]; then
    arguments+=(--pull)
  fi
  local suffix=""
  [ "$PROFILE" = e2e ] && suffix=-e2e
  case $BUILD_SCOPE in
    frontend) arguments+=("customer${suffix:--web}" "staff${suffix:--web}") ;;
    backend) arguments+=("api${suffix}") ;;
  esac
  log "Building images (${BUILD_SCOPE})"
  compose "${arguments[@]}"
}

start_stages() {
  local -a stages
  local stage
  if [ "$PROFILE" = production ]; then
    stages=("${PRODUCTION_STAGES[@]}")
  else
    stages=("${E2E_STAGES[@]}")
  fi

  for stage in "${stages[@]}"; do
    log "Starting: ${stage}"
    # shellcheck disable=SC2086  # a stage is a deliberate word list of service names.
    compose up -d --no-build --wait --wait-timeout "$WAIT_TIMEOUT" $stage ||
      die "stage '${stage}' did not become ready within ${WAIT_TIMEOUT}s. Inspect it with: ${SCRIPT_NAME} -p ${PROFILE} --logs <service>"
  done
}

verify_readiness() {
  local api_service=api readiness
  if [ "$PROFILE" = e2e ]; then
    api_service=api-e2e
  fi

  log "Verifying API readiness (database and object storage)"
  readiness=$(compose exec -T "$api_service" wget -q -O - http://localhost:8080/actuator/health/readiness 2>/dev/null || true)
  [ -n "$readiness" ] || die "the API did not answer its readiness probe"
  info "$readiness"
  case $readiness in
    *'"status":"UP"'*) ;;
    *) die "the API is not ready: ${readiness}" ;;
  esac
}

report_endpoints() {
  local domain port
  log "Endpoints"
  if [ "$PROFILE" = production ]; then
    domain=$(config_value DOMAIN)
    port=$(config_value PRODUCTION_HTTPS_PORT)
    port=${port:-443}
    if [ "$port" = 443 ]; then
      info "customer: https://order.${domain}"
      info "staff:    https://${domain} (app.${domain} redirects here)"
      info "webhooks: https://api.${domain}/api/webhooks/paymongo/{test,live}"
    else
      info "customer: https://order.${domain}:${port}"
      info "staff:    https://${domain}:${port} (app.${domain} redirects here)"
      info "webhooks: https://api.${domain}:${port}/api/webhooks/paymongo/{test,live}"
      warn "host port ${port} is not 443; public TCP 443 must still reach it unchanged for ACME and port-free QR URLs"
    fi
  else
    domain=$(config_value E2E_DOMAIN)
    domain=${domain:-localtest.me}
    port=$(config_value E2E_HTTPS_PORT)
    port=${port:-8443}
    info "customer: https://order.${domain}:${port}"
    info "staff:    https://app.${domain}:${port}"
    info "the e2e profile uses an internal CA, so browsers warn about the certificate"
  fi
}

show_status() {
  log "Stack status (profile: ${PROFILE})"
  compose ps
}

deploy() {
  log "QuickDish deployment"
  record_release
  if [ "$PROFILE" = production ]; then
    [ "$SECRETS_SOURCE" = infisical ] || [ -f "$ENV_FILE" ] ||
      die "env file '${ENV_FILE}' not found; copy .env.example and fill in every production secret, or configure Infisical in ${INFISICAL_CONFIG}"
    check_production_configuration
    confirm_production
  elif [ "$SECRETS_SOURCE" = env-file ] && [ ! -f "$ENV_FILE" ]; then
    warn "env file '${ENV_FILE}' not found; the e2e profile falls back to its Compose defaults"
  fi

  log "Validating the Compose configuration"
  compose config --quiet
  info "ok"

  if [ "$DO_BUILD" -eq 1 ]; then
    build_images
  fi
  start_stages
  verify_readiness
  report_images
  show_status
  report_endpoints
  log "Deployment complete"
}

main() {
  parse_arguments "$@"
  cd -- "$REPO_ROOT"
  check_tooling
  if [ "$SECRETS_SOURCE" = infisical ]; then
    load_infisical_secrets
    # Only reached inside `infisical run`; the token is no longer needed.
    unset INFISICAL_TOKEN
  fi

  case $ACTION in
    deploy) deploy ;;
    status) show_status ;;
    logs) compose logs --follow --tail 200 "$LOGS_SERVICE" ;;
    down)
      log "Stopping the ${PROFILE} stack (volumes are kept)"
      compose down --remove-orphans
      ;;
  esac
}

main "$@"
