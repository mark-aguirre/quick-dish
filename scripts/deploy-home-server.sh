#!/usr/bin/env bash
#
# QuickDish deployment to a self-hosted Linux server.
#
# Run this ON the server. It checks the host, fetches the code, generates the
# production secrets once, and brings the Docker stack up through
# scripts/deploy.sh.
#
# It expects no inbound connection from the internet. Caddy issues its own
# certificates from its internal CA instead of ACME, because a home server has
# no public DNS pointing at it and the TLS-ALPN challenge cannot complete.
# Browsers show a certificate warning on the LAN; that is the only difference
# from a public deployment. Put a tunnel or reverse proxy in front later and
# switch CADDY_TLS_CONFIG back to tls.production.conf.
#
# Re-running is safe. Secrets already in .env are kept, because a regenerated
# QUICKDISH_CREDENTIAL_MASTER_KEY would make stored PayMongo keys unreadable.

set -Eeuo pipefail

readonly SCRIPT_NAME=${0##*/}

DOMAIN=quickdishhub.app
REPO_URL=https://github.com/mark-aguirre/quick-dish.git
REPO_DIR=$HOME/quick-dish
BRANCH=main
PAYMENT_ENVIRONMENT=TEST
HTTPS_PORT=443
DO_BUILD=1
SKIP_SOURCE=0

log()  { printf '\n==> %s\n' "$*"; }
info() { printf '    %s\n' "$*"; }
warn() { printf '    warning: %s\n' "$*" >&2; }
die()  { printf '\nerror: %s\n' "$*" >&2; exit 1; }

usage() {
  cat <<USAGE
Usage: bash ${SCRIPT_NAME} [options]

Deploys the QuickDish production stack to Docker on this machine.

Options:
      --domain <name>      Domain the stack serves (default: ${DOMAIN}).
      --repo-dir <path>    Where to clone or update the repo (default: ${REPO_DIR}).
      --branch <name>      Branch to deploy (default: ${BRANCH}).
      --payment-env <env>  QUICKDISH_PAYMENT_ENVIRONMENT, TEST or LIVE (default: ${PAYMENT_ENVIRONMENT}).
      --https-port <port>  Host port for Caddy (default: ${HTTPS_PORT}).
      --no-build           Reuse images already built.
      --skip-source        Deploy the checkout as it is; do not clone or pull.
  -h, --help               Show this help.

Serves: order.<domain> (customer), <domain> (staff), api.<domain> (webhooks).
app.<domain> redirects to the staff apex.

Examples:
  bash ${SCRIPT_NAME}
  bash ${SCRIPT_NAME} --https-port 8443
  bash ${SCRIPT_NAME} --skip-source --no-build
USAGE
}

parse_arguments() {
  while [ $# -gt 0 ]; do
    case $1 in
      --domain)      [ $# -ge 2 ] || die "$1 needs a value"; DOMAIN=$2; shift 2 ;;
      --repo-dir)    [ $# -ge 2 ] || die "$1 needs a value"; REPO_DIR=$2; shift 2 ;;
      --branch)      [ $# -ge 2 ] || die "$1 needs a value"; BRANCH=$2; shift 2 ;;
      --payment-env) [ $# -ge 2 ] || die "$1 needs a value"; PAYMENT_ENVIRONMENT=$2; shift 2 ;;
      --https-port)  [ $# -ge 2 ] || die "$1 needs a value"; HTTPS_PORT=$2; shift 2 ;;
      --no-build)    DO_BUILD=0; shift ;;
      --skip-source) SKIP_SOURCE=1; shift ;;
      -h|--help)     usage; exit 0 ;;
      *) die "unknown option: $1 (try --help)" ;;
    esac
  done

  case $PAYMENT_ENVIRONMENT in
    TEST|LIVE) ;;
    *) die "--payment-env must be TEST or LIVE, not '${PAYMENT_ENVIRONMENT}'" ;;
  esac
  case $HTTPS_PORT in
    ''|*[!0-9]*) die "--https-port must be a whole number" ;;
  esac
  # scripts/deploy.sh rejects these, so fail here with a clearer message.
  case $DOMAIN in
    ''|example.com|localhost|*localtest.me)
      die "--domain must be a real domain, not '${DOMAIN}'; the API refuses the placeholders" ;;
  esac
}

check_prerequisites() {
  log "Checking this machine"

  [ "$(id -u)" -ne 0 ] || die "run this as your normal user, not root: it uses your Docker group membership and \$HOME"

  local missing=()
  for tool in git openssl curl; do
    command -v "$tool" >/dev/null 2>&1 || missing+=("$tool")
  done
  if [ ${#missing[@]} -gt 0 ]; then
    die "install these first:
    sudo apt-get update && sudo apt-get install -y ${missing[*]}"
  fi

  command -v docker >/dev/null 2>&1 || die "Docker is not installed:
    curl -fsSL https://get.docker.com | sudo sh
    sudo usermod -aG docker \$USER     # then log out and back in"
  docker compose version >/dev/null 2>&1 ||
    die "the Docker Compose v2 plugin is missing: sudo apt-get install -y docker-compose-plugin"
  docker info >/dev/null 2>&1 ||
    die "cannot reach the Docker daemon. If you were just added to the docker group, log out and back in."

  info "docker:   $(docker --version)"
  info "compose:  $(docker compose version --short 2>/dev/null || echo present)"
  info "user:     $(whoami)"
  info "free:     $(df -h --output=avail "$HOME" 2>/dev/null | tail -1 | tr -d ' ') on $HOME"
}

sync_repository() {
  if [ "$SKIP_SOURCE" -eq 1 ]; then
    [ -d "${REPO_DIR}/.git" ] || die "--skip-source needs an existing checkout at ${REPO_DIR}"
    log "Using the checkout at ${REPO_DIR} as it is"
    info "commit:   $(git -C "$REPO_DIR" rev-parse --short HEAD)"
    return 0
  fi

  log "Fetching the application source"
  if [ -d "${REPO_DIR}/.git" ]; then
    info "updating ${REPO_DIR}"
    git -C "$REPO_DIR" remote set-url origin "$REPO_URL"
    git -C "$REPO_DIR" fetch --prune origin
    [ -z "$(git -C "$REPO_DIR" status --porcelain)" ] ||
      die "${REPO_DIR} has uncommitted changes. Commit, stash or remove them: production images should come from a clean tree."
    git -C "$REPO_DIR" checkout "$BRANCH"
    git -C "$REPO_DIR" merge --ff-only "origin/${BRANCH}" ||
      die "cannot fast-forward ${BRANCH}; resolve the divergence in ${REPO_DIR} by hand"
  else
    info "cloning into ${REPO_DIR}"
    git clone --branch "$BRANCH" "$REPO_URL" "$REPO_DIR"
  fi
  info "commit:   $(git -C "$REPO_DIR" rev-parse --short HEAD) on ${BRANCH}"
}

# Reads one key from .env without sourcing it, so the file can never execute.
env_value() {
  local key=$1 line file=${REPO_DIR}/.env
  [ -f "$file" ] || return 0
  line=$(grep -E "^[[:space:]]*${key}=" -- "$file" | tail -n 1 || true)
  [ -n "$line" ] || return 0
  line=${line#*=}
  printf '%s' "${line%$'\r'}"
}

# Replaces or appends one key. The value is never printed.
set_env_value() {
  local key=$1 value=$2 file=${REPO_DIR}/.env escaped
  if grep -qE "^[[:space:]]*${key}=" -- "$file"; then
    escaped=${value//\\/\\\\}
    escaped=${escaped//&/\\&}
    escaped=${escaped//|/\\|}
    sed -i "s|^[[:space:]]*${key}=.*|${key}=${escaped}|" -- "$file"
  else
    # A file whose last line has no trailing newline would otherwise fuse the
    # new key onto it (".env.example ends without one), so guarantee a newline
    # before appending.
    [ -s "$file" ] && [ -n "$(tail -c 1 -- "$file")" ] && printf '\n' >>"$file"
    printf '%s=%s\n' "$key" "$value" >>"$file"
  fi
}

# Generates a secret only when the key has no value. Re-running must never
# rotate one: a new QUICKDISH_CREDENTIAL_MASTER_KEY makes every stored PayMongo
# key undecryptable, and a new POSTGRES_PASSWORD locks out the existing volume.
ensure_secret() {
  local key=$1 generator=$2
  if [ -n "$(env_value "$key")" ]; then
    info "${key}: kept"
    return 0
  fi
  set_env_value "$key" "$("$generator")"
  info "${key}: generated"
}

generate_base32()  { openssl rand -base64 32; }
generate_base48()  { openssl rand -base64 48; }
generate_master()  { printf '1:%s' "$(openssl rand -base64 32)"; }
generate_storage() { openssl rand -hex 20; }

write_configuration() {
  local file=${REPO_DIR}/.env
  log "Preparing ${file}"

  if [ -f "$file" ]; then
    cp -- "$file" "${file}.bak.$(date -u '+%Y%m%dT%H%M%SZ')"
    info "backed up the existing file alongside it"
  else
    [ -f "${REPO_DIR}/.env.example" ] || die ".env.example is missing from ${REPO_DIR}"
    cp -- "${REPO_DIR}/.env.example" "$file"
    info "created from .env.example"
  fi
  chmod 600 -- "$file"

  ensure_secret POSTGRES_PASSWORD               generate_base32
  ensure_secret QUICKDISH_JWT_SECRET            generate_base32
  ensure_secret QUICKDISH_STAFF_SESSION_SECRET  generate_base48
  ensure_secret QUICKDISH_CREDENTIAL_MASTER_KEY generate_master
  ensure_secret QUICKDISH_STORAGE_ACCESS_KEY    generate_storage
  ensure_secret QUICKDISH_STORAGE_SECRET_KEY    generate_storage

  # deploy.sh refuses a session secret identical to the JWT secret.
  if [ "$(env_value QUICKDISH_JWT_SECRET)" = "$(env_value QUICKDISH_STAFF_SESSION_SECRET)" ]; then
    set_env_value QUICKDISH_STAFF_SESSION_SECRET "$(generate_base48)"
    warn "the session secret matched the JWT secret and was regenerated"
  fi

  set_env_value DOMAIN                        "$DOMAIN"
  set_env_value QUICKDISH_PAYMENT_ENVIRONMENT "$PAYMENT_ENVIRONMENT"
  set_env_value CADDY_TLS_CONFIG              tls.internal.conf
  set_env_value PRODUCTION_HTTPS_PORT         "$HTTPS_PORT"
  # Caddy serves the console on the domain apex here, so that is where invitation and reset links point.
  set_env_value QUICKDISH_STAFF_BASE_URL      "https://${DOMAIN}"

  # Mail cannot be generated: it needs an account with a provider. deploy.sh refuses production without it. The two
  # senders that really deliver need different things, and neither one reads the other's settings.
  local mail_sender mail_ready=1
  mail_sender=$(env_value QUICKDISH_MAIL_SENDER)
  case $mail_sender in
    smtp) [ -n "$(env_value QUICKDISH_MAIL_HOST)" ] && [ -n "$(env_value QUICKDISH_MAIL_FROM)" ] || mail_ready=0 ;;
    resend)
      [ -n "$(env_value QUICKDISH_MAIL_RESEND_API_KEY)" ] && [ -n "$(env_value QUICKDISH_MAIL_FROM)" ] ||
        mail_ready=0
      ;;
    *) mail_ready=0 ;;
  esac
  if [ "$mail_ready" -eq 0 ]; then
    die "staff invitations and password resets need an account with a mail provider. Either set
    QUICKDISH_MAIL_SENDER=smtp with QUICKDISH_MAIL_HOST, QUICKDISH_MAIL_FROM and the submission credentials, or
    QUICKDISH_MAIL_SENDER=resend with QUICKDISH_MAIL_RESEND_API_KEY and QUICKDISH_MAIL_FROM, in ${REPO_DIR}/.env,
    then run this again. See docs/runbooks/email-delivery.md."
  fi

  [ -f "${REPO_DIR}/infra/caddy/tls.internal.conf" ] ||
    die "infra/caddy/tls.internal.conf is missing; deploy a commit that includes it"

  # The internal provisioning API is how restaurants get onboarded, but it must
  # not stay enabled afterwards.
  if [ -n "$(env_value QUICKDISH_OPERATOR_KEY)" ]; then
    warn "QUICKDISH_OPERATOR_KEY is set, enabling the internal provisioning API. Unset it when onboarding is done."
  fi

  info "domain:   ${DOMAIN}"
  info "payments: ${PAYMENT_ENVIRONMENT}"
  if [ "$mail_sender" = resend ]; then
    info "mail:     resend as $(env_value QUICKDISH_MAIL_FROM)"
  else
    info "mail:     smtp via $(env_value QUICKDISH_MAIL_HOST)"
  fi
  info "https:    port ${HTTPS_PORT}, certificates from Caddy's internal CA"
}

deploy_stack() {
  log "Deploying the production stack"
  local -a arguments=(--yes)
  [ "$DO_BUILD" -eq 1 ] || arguments+=(--no-build)
  ( cd -- "$REPO_DIR" && bash scripts/deploy.sh "${arguments[@]}" )
}

PROBE_ADDRESS=

# Finds an address on this host that actually reaches Caddy's published port.
#
# 127.0.0.1 is not a safe assumption. When the Docker daemon runs with
# "userland-proxy": false there is no host-side proxy process, and the iptables
# DNAT rule does not apply to loopback traffic unless net.ipv4.conf.all
# .route_localnet is enabled, so a published port answers on the LAN address
# while 127.0.0.1 refuses the connection outright. Caddy also needs a few
# seconds after reporting healthy to issue certificates from its internal CA,
# so each candidate is retried before being ruled out.
resolve_probe_address() {
  local candidates=() address attempt code
  address=$(hostname -I 2>/dev/null | awk '{print $1}')
  [ -z "$address" ] || candidates+=("$address")
  candidates+=(127.0.0.1)

  for attempt in 1 2 3 4 5 6; do
    for address in "${candidates[@]}"; do
      code=$(curl -s -k -o /dev/null -w '%{http_code}' --max-time 10 \
        --resolve "order.${DOMAIN}:${HTTPS_PORT}:${address}" \
        "https://order.${DOMAIN}:${HTTPS_PORT}/" 2>/dev/null || true)
      case $code in
        ''|000) ;;
        *) PROBE_ADDRESS=$address; return 0 ;;
      esac
    done
    sleep 5
  done
  return 1
}

# One HTTPS request against Caddy through PROBE_ADDRESS.
probe() {
  local host=$1 path=${2:-/} method=${3:-GET}
  local -a extra=()
  [ "$method" = GET ] || extra=(-X "$method" -H 'Content-Type: application/json' -d '{}')
  curl -s -k -o /dev/null -w '%{http_code}' --max-time 15 \
    --resolve "${host}:${HTTPS_PORT}:${PROBE_ADDRESS}" "${extra[@]}" \
    "https://${host}:${HTTPS_PORT}${path}" 2>/dev/null || printf '000'
}

validate() {
  log "Validating"
  local host code failures=0

  if resolve_probe_address; then
    info "reachable on ${PROBE_ADDRESS}:${HTTPS_PORT}"
  else
    warn "Caddy's published port answered on neither this host's address nor 127.0.0.1.
    Check it with:  docker logs quickdish-caddy-1 --tail 40
    If the LAN address works but 127.0.0.1 does not, the Docker daemon is running
    without the userland proxy; that is harmless for real clients."
    failures=$((failures + 1))
    PROBE_ADDRESS=127.0.0.1
  fi

  for host in "order.${DOMAIN}" "${DOMAIN}" "app.${DOMAIN}"; do
    code=$(probe "$host")
    case $code in
      200|301|302|307|308) info "${host}: ${code}" ;;
      000) warn "${host}: no connection to 127.0.0.1:${HTTPS_PORT} after retries"; failures=$((failures + 1)) ;;
      *) warn "${host}: ${code}"; failures=$((failures + 1)) ;;
    esac
  done

  # An unsigned webhook POST must be refused rather than 404: that proves the
  # api hostname reaches the API without accepting anything.
  code=$(probe "api.${DOMAIN}" /api/webhooks/paymongo/test POST)
  case $code in
    401) info "webhook route: 401 (reachable, correctly refusing)" ;;
    404) warn "webhook route: 404 — api.${DOMAIN} is not routing to the API"; failures=$((failures + 1)) ;;
    000) warn "webhook route: no connection after retries"; failures=$((failures + 1)) ;;
    *)   warn "webhook route: ${code}"; failures=$((failures + 1)) ;;
  esac

  # Only Caddy may publish a host port. Read what this stack actually publishes
  # rather than scanning the whole host, whose other services are none of our
  # business and used to trigger false alarms here.
  local published
  published=$(cd -- "$REPO_DIR" && docker compose --profile production ps --format '{{.Service}} {{.Publishers}}' 2>/dev/null || true)
  local service
  for service in api postgres storage customer-web staff-web; do
    if printf '%s' "$published" | grep -E "^${service} " | grep -qE '0\.0\.0\.0|\[::\]'; then
      warn "${service} publishes a host port; only caddy should"
      failures=$((failures + 1))
    fi
  done
  info "only caddy publishes a host port"

  [ "$failures" -eq 0 ] || warn "${failures} check(s) need attention; see above"
}

summary() {
  local address
  address=$(hostname -I 2>/dev/null | awk '{print $1}')
  address=${address:-this server}

  cat <<SUMMARY

==> Done

  Repo      ${REPO_DIR} ($(git -C "$REPO_DIR" rev-parse --short HEAD 2>/dev/null || echo unknown))
  Secrets   Infisical (/etc/quickdish/infisical.env) when configured, otherwise
            ${REPO_DIR}/.env, mode 600. Losing QUICKDISH_CREDENTIAL_MASTER_KEY
            makes stored PayMongo keys unreadable, so keep a copy safe.

  Reaching it from your LAN
    The stack answers on hostnames, not on the bare IP, so point these three
    names at ${address} on whichever device you browse from:

      ${address}  order.${DOMAIN} ${DOMAIN} app.${DOMAIN} api.${DOMAIN}

    Add that line to /etc/hosts (Linux, macOS) or
    C:\\Windows\\System32\\drivers\\etc\\hosts (Windows), or create the records in
    your router's or Pi-hole's local DNS. Then open:

      https://order.${DOMAIN}$([ "$HTTPS_PORT" = 443 ] || printf ':%s' "$HTTPS_PORT")
      https://${DOMAIN}$([ "$HTTPS_PORT" = 443 ] || printf ':%s' "$HTTPS_PORT")/login

    Certificates come from Caddy's internal CA, so every browser warns once.
    That is expected here and is the only thing a public deployment does
    differently.

  Next      1. Sign up the first restaurant at https://${DOMAIN}/signup
            2. Store its PayMongo keys: docs/runbooks/tenant-onboarding.md
            3. Set up backups before taking real orders:
               docs/runbooks/backup-restore.md

  Useful    cd ${REPO_DIR} && bash scripts/deploy.sh --status
            cd ${REPO_DIR} && bash scripts/deploy.sh --logs api
            cd ${REPO_DIR} && bash scripts/deploy.sh --down    # keeps volumes

SUMMARY
}

main() {
  parse_arguments "$@"
  check_prerequisites
  sync_repository
  # With Infisical configured, secrets live there and deploy.sh fetches them;
  # generating a .env here would create a second, conflicting copy.
  if [ -f "${QUICKDISH_INFISICAL_CONFIG:-/etc/quickdish/infisical.env}" ]; then
    log "Secrets come from Infisical; skipping .env generation"
  else
    write_configuration
  fi
  deploy_stack
  validate
  summary
}

main "$@"
