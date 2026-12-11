#!/usr/bin/env bash
#
# Copyright (C) 2017-2026 Dominic Heutelbeck (dominic@heutelbeck.com)
#
# SPDX-License-Identifier: Apache-2.0
#
# Smoke test for a built SAPL Node. Exercises every CLI command plus a server
# and client round trip, so a broken build is caught before any release asset
# is published. This is the single source of truth for binary level testing.
# The node under test is passed as the launch command, so the same script gates
# the native binary in CI and validates the JVM build locally with no second
# file to drift out of sync.
#
# Usage:
#   .github/scripts/native-node-smoke-test.sh ./sapl-node/target/sapl
#   .github/scripts/native-node-smoke-test.sh java -cp "<classpath>" io.sapl.node.SaplNodeApplication
#
# The attribute repository case starts PostgreSQL in a container and needs
# docker, openssl, keytool and curl. Without docker it fails, unless SMOKE_SKIP_DATABASE=1
# says that the machine has none.
#
set -u

if [[ "$#" -gt 0 ]]; then SAPL=("$@"); else SAPL=("sapl-node/target/sapl"); fi
PORT="${SMOKE_PORT:-8099}"
WORK="$(mktemp -d)"
POLICIES="$WORK/policies"
SERVER_PID=""
DATABASE=""
DATABASE_IMAGE="postgres:18.6"
PASS=0
FAIL=0
PERMIT_DECISION='"decision":"PERMIT"'

cleanup() {
    if [[ -n "$SERVER_PID" ]]; then
        kill "$SERVER_PID" 2>/dev/null || true
        wait "$SERVER_PID" 2>/dev/null || true
    fi
    if [[ -n "$DATABASE" ]]; then
        docker rm -f -v "$DATABASE" >/dev/null 2>&1 || true
    fi
    rm -rf "$WORK"
    return
}
trap cleanup EXIT

pass() {
    local description="$1"
    PASS=$((PASS + 1))
    printf 'PASS  %s\n' "$description"
    return
}

fail() {
    local description="$1" detail="${2:-}"
    FAIL=$((FAIL + 1))
    printf 'FAIL  %s\n' "$description"
    [[ -n "$detail" ]] && printf '      %s\n' "$detail"
    return
}

# expect_exit <description> <expected-code> <command...>
expect_exit() {
    local description="$1" expected="$2"
    shift 2
    "$@" >/dev/null 2>&1
    local actual=$?
    if [[ "$actual" = "$expected" ]]; then
        pass "$description (exit $actual)"
    else
        fail "$description" "expected exit $expected, got $actual"
    fi
    return
}

# expect_output <description> <needle> <command...>
expect_output() {
    local description="$1" needle="$2"
    shift 2
    local output
    output="$("$@" 2>/dev/null)"
    case "$output" in
    *"$needle"*) pass "$description" ;;
    *) fail "$description" "output did not contain '$needle': ${output:-<empty>}" ;;
    esac
    return
}

# expect_file <description> <path>
expect_file() {
    local description="$1" path="$2"
    if [[ -s "$path" ]]; then pass "$description"; else fail "$description" "missing or empty file: $path"; fi
    return
}

# wait_for_health: succeeds once the server answers health UP, fails when it
# ended or did not get there in a minute.
wait_for_health() {
    for _ in $(seq 1 60); do
        if curl -fsS "http://localhost:$PORT/actuator/health" 2>/dev/null | grep -q '"status":"UP"'; then
            return 0
        fi
        kill -0 "$SERVER_PID" 2>/dev/null || return 1
        sleep 1
    done
    return 1
}

# stop_server: ends the server gracefully, so that the bean-destroy path runs.
stop_server() {
    if [[ -n "$SERVER_PID" ]]; then
        kill -TERM "$SERVER_PID" 2>/dev/null || true
        wait "$SERVER_PID" 2>/dev/null || true
        SERVER_PID=""
    fi
    return
}

# expect_no_reflection_errors <description> <log>
expect_no_reflection_errors() {
    local description="$1" log="$2"
    if grep -qE "$reflectionPattern" "$log"; then
        fail "$description" "$(grep -m1 -E "$reflectionPattern" "$log")"
    else
        pass "$description"
    fi
    return
}

# attribute_api <instance> <operation> <body>: prints the body of the answer and its status
# on a last line.
attribute_api() {
    local instance="$1" operation="$2" body="$3"
    curl -sS -X POST -H 'Content-Type: application/json' -d "$body" -w '\n%{http_code}' \
        "http://localhost:$PORT/api/attributes/$instance/$operation" 2>&1
    return
}

printf 'SAPL smoke test\n  node: %s\n  workdir: %s\n\n' "${SAPL[*]}" "$WORK"

mkdir -p "$POLICIES"
# indexing is forced to SMTDD so the server round trip below exercises the
# structural-equality index path. That path reads operator record components
# reflectively and fails in a native image unless they are registered, which is
# the regression guard for that class of native-image-only failure.
cat >"$POLICIES/pdp.json" <<'JSON'
{
  "algorithm": { "votingMode": "PRIORITY_DENY", "defaultDecision": "ABSTAIN", "errorHandling": "PROPAGATE" },
  "compilerOptions": { "indexing": "SMTDD" }
}
JSON
cat >"$POLICIES/permit-use.sapl" <<'SAPL_POLICY'
policy "permit use"
permit subject == "housemd" & action == "use" & resource == "MRT";
SAPL_POLICY
cat >"$POLICIES/deny-delete.sapl" <<'SAPL_POLICY'
policy "deny delete"
deny subject == "housemd" & action == "delete" & resource == "MRT";
SAPL_POLICY
# Several policies sharing operands with equality on distinct constants. This is
# what makes the SMTDD index group predicates and compare operators structurally,
# the path that broke in the native image. They do not match the housemd/MRT
# requests above, so the existing assertions are unaffected.
for roleIndex in 1 2 3 4 5 6; do
    cat >"$POLICIES/role-$roleIndex.sapl" <<SAPL_POLICY
policy "role $roleIndex"
permit
    subject.role == "role$roleIndex";
    resource.type == "type$roleIndex";
    action == "read";
SAPL_POLICY
done
cat >"$POLICIES/smoke.sapltest" <<'SAPL_TEST'
requirement "smoke" {
    scenario "house can use mrt"
        when "housemd" attempts "use" on "MRT"
        expect permit;
}
SAPL_TEST

S='"housemd"'
USE='"use"'
DELETE='"delete"'
MRT='"MRT"'

# Startup and discovery
expect_exit   "--version"                0 "${SAPL[@]}" --version
expect_output "--version reports node"   "SAPL Node" "${SAPL[@]}" --version
expect_exit   "--help"                   0 "${SAPL[@]}" --help

# One-shot evaluation against a directory
expect_output "decide-once permit"       "$PERMIT_DECISION" "${SAPL[@]}" decide-once --dir "$POLICIES" -s "$S" -a "$USE" -r "$MRT"
expect_exit   "check permit"             0 "${SAPL[@]}" check --dir "$POLICIES" -s "$S" -a "$USE" -r "$MRT"
expect_exit   "check deny"               3 "${SAPL[@]}" check --dir "$POLICIES" -s "$S" -a "$DELETE" -r "$MRT"
expect_exit   "check not-applicable"     4 "${SAPL[@]}" check --dir "$POLICIES" -s '"nobody"' -a "$USE" -r "$MRT"

# Streaming evaluation, bounded so it cannot hang the run
streamLine="$(timeout 15 "${SAPL[@]}" decide --dir "$POLICIES" -s "$S" -a "$USE" -r "$MRT" 2>/dev/null | head -1)"
case "$streamLine" in
*"$PERMIT_DECISION"*) pass "decide stream first line permit" ;;
*) fail "decide stream first line permit" "got: ${streamLine:-<empty>}" ;;
esac

# Policy tests and coverage
expect_exit "test passes" 0 "${SAPL[@]}" test --dir "$POLICIES" --output "$WORK/coverage"

# Bundle lifecycle: keygen, create, sign, verify, inspect
expect_exit "bundle keygen" 0 "${SAPL[@]}" bundle keygen -o "$WORK/key"
expect_file "bundle keygen private key" "$WORK/key.pem"
expect_file "bundle keygen public key" "$WORK/key.pub"
expect_exit "bundle create" 0 "${SAPL[@]}" bundle create -i "$POLICIES" -o "$WORK/smoke.saplbundle"
expect_file "bundle file created" "$WORK/smoke.saplbundle"
expect_exit "bundle sign" 0 "${SAPL[@]}" bundle sign -b "$WORK/smoke.saplbundle" -k "$WORK/key.pem"
expect_exit "bundle verify" 0 "${SAPL[@]}" bundle verify -b "$WORK/smoke.saplbundle" -k "$WORK/key.pub"
expect_exit "bundle inspect" 0 "${SAPL[@]}" bundle inspect -b "$WORK/smoke.saplbundle"
expect_output "decide-once via signed bundle" "$PERMIT_DECISION" "${SAPL[@]}" decide-once --bundle "$WORK/smoke.saplbundle" --public-key "$WORK/key.pub" -s "$S" -a "$USE" -r "$MRT"

# Credential generation
expect_output "generate basic" "Password:" "${SAPL[@]}" generate basic
expect_output "generate apikey" "sapl_" "${SAPL[@]}" generate apikey

# Performance tools are wired (no full run in a smoke test)
expect_exit "benchmark wired" 0 "${SAPL[@]}" benchmark --help
expect_exit "loadtest wired" 0 "${SAPL[@]}" loadtest --help

# Server and client round trip
printf '\nStarting server on port %s\n' "$PORT"
"${SAPL[@]}" server --no-auth --server.port="$PORT" \
    --io.sapl.pdp.embedded.pdpConfigType=DIRECTORY \
    --io.sapl.pdp.embedded.configPath="$POLICIES" \
    --io.sapl.pdp.embedded.policiesPath="$POLICIES" >"$WORK/server.log" 2>&1 &
SERVER_PID=$!

if wait_for_health; then
    pass "server reaches health UP"
    expect_output "client decide-once over HTTP" "$PERMIT_DECISION" \
        "${SAPL[@]}" decide-once --remote --insecure --url "http://localhost:$PORT" -s "$S" -a "$USE" -r "$MRT"
else
    fail "server reaches health UP" "see server log below"
    tail -n 20 "$WORK/server.log"
fi

# Graceful shutdown so the bean-destroy path runs, then assert the whole server
# lifecycle (startup and shutdown) is free of native reflection errors. In a
# native image a missing reflection registration only surfaces at runtime, so
# this is the gate against that class of regression.
reflectionPattern='MissingReflectionRegistrationError|Cannot reflectively|UnsupportedFeatureError|reachability-metadata'
stop_server
expect_no_reflection_errors "server lifecycle free of native reflection errors" "$WORK/server.log"

# Attribute repository instance on PostgreSQL with TLS, whose certificate the
# trust store of the node holds. The settings of an instance are bound to
# records, and the PostgreSQL driver creates the socket factory of its TLS
# connections by its class name. Both use
# reflection, which a native image only has where it is registered, and a
# missing registration only shows when a node with such an instance starts and
# connects. The PDP id uses the instance through its pdp.json, a value is
# written and read back through the Attribute API, and the database is asked
# whether the sessions of the attribute repository use TLS.
attribute_repository_case() {
    local certs="$WORK/certs" config="$WORK/config" pdp="$WORK/attribute-pdp"
    local password trust_password port written read sessions
    local -a trust
    mkdir -p "$certs" "$config" "$pdp"
    password="$(openssl rand -hex 16)"
    trust_password="$(openssl rand -hex 16)"
    openssl req -x509 -newkey rsa:2048 -nodes -days 2 -subj "/CN=localhost" \
        -addext "subjectAltName=DNS:localhost,IP:127.0.0.1" \
        -keyout "$certs/key.pem" -out "$certs/certificate.pem" >/dev/null 2>&1

    if ! keytool -importcert -noprompt -alias attribute-db -file "$certs/certificate.pem" \
        -keystore "$certs/trust.p12" -storetype PKCS12 -storepass "$trust_password" >/dev/null 2>&1; then
        fail "trust store with the certificate of the database is created" "keytool could not create it"
        return
    fi
    trust=("-Djavax.net.ssl.trustStore=$certs/trust.p12" "-Djavax.net.ssl.trustStoreType=PKCS12"
        "-Djavax.net.ssl.trustStorePassword=$trust_password")

    # PostgreSQL reads its key only if the user of the database owns it and
    # nobody else may read it, so the container copies it before the start.
    DATABASE="$(docker create -e POSTGRES_PASSWORD="$password" -p 127.0.0.1::5432 --entrypoint sh \
        "$DATABASE_IMAGE" -c 'install -o postgres -g postgres -m 0600 /certs/key.pem /tmp/server.key \
            && install -o postgres -g postgres -m 0644 /certs/certificate.pem /tmp/server.crt \
            && exec docker-entrypoint.sh "$0" "$@" -c ssl=on \
               -c ssl_cert_file=/tmp/server.crt -c ssl_key_file=/tmp/server.key' postgres)"
    if [[ -z "$DATABASE" ]] || ! docker cp "$certs" "$DATABASE:/certs" >/dev/null || ! docker start "$DATABASE" >/dev/null; then
        fail "attribute repository database starts" "docker could not create or start $DATABASE_IMAGE"
        return
    fi
    for _ in $(seq 1 60); do
        docker exec "$DATABASE" pg_isready -q -h 127.0.0.1 -U postgres 2>/dev/null && break
        sleep 1
    done
    port="$(docker port "$DATABASE" 5432/tcp | head -1 | sed 's/.*://')"

    cat >"$config/application.yml" <<YAML
io.sapl.pdp.embedded.attributeRepositories:
  instances:
    smoke:
      type: postgres
      host: localhost
      port: $port
      database: postgres
      username: postgres
      password: \${SMOKE_DATABASE_PASSWORD}
      receiptRetention: P7D
      pdpIds:
        allow: [default]
YAML
    cp "$POLICIES"/*.sapl "$pdp/"
    cat >"$pdp/pdp.json" <<'JSON'
{
  "algorithm": { "votingMode": "PRIORITY_DENY", "defaultDecision": "ABSTAIN", "errorHandling": "PROPAGATE" },
  "attributeRepository": "smoke"
}
JSON

    printf '\nStarting server with an attribute repository instance on PostgreSQL\n'
    # A JVM and a native image both take the options of the trust store behind
    # their first word, in front of the command.
    SMOKE_DATABASE_PASSWORD="$password" "${SAPL[0]}" "${trust[@]}" "${SAPL[@]:1}" server --no-auth \
        --server.port="$PORT" \
        --spring.config.additional-location="file:$config/" \
        --io.sapl.pdp.embedded.pdpConfigType=DIRECTORY \
        --io.sapl.pdp.embedded.configPath="$pdp" \
        --io.sapl.pdp.embedded.policiesPath="$pdp" >"$WORK/attribute-server.log" 2>&1 &
    SERVER_PID=$!

    if wait_for_health; then
        pass "server with an attribute repository instance on PostgreSQL reaches health UP"
        written="$(attribute_api smoke write '{"operations":[{"entity":"alice","name":"user.role","value":"admin"}]}')"
        read="$(attribute_api smoke read '{"entity":"alice","name":"user.role"}')"
        if [[ "$written" = $'\n204' && "$read" = $'"admin"\n200' ]]; then
            pass "attribute value written to PostgreSQL and read back"
        else
            fail "attribute value written to PostgreSQL and read back" \
                "write answered '${written//$'\n'/ }', read answered '${read//$'\n'/ }'"
        fi
        sessions="$(docker exec "$DATABASE" psql -U postgres -At -c "select count(*) filter (where s.ssl), \
            count(*) filter (where not s.ssl) from pg_stat_activity a join pg_stat_ssl s using (pid) \
            where a.application_name = 'sapl-attribute-repository'" 2>&1)"
        case "$sessions" in
        0\|* | *\|[1-9]*) fail "sessions of the attribute repository use TLS" "with TLS|without TLS: $sessions" ;;
        [1-9]*\|0) pass "sessions of the attribute repository use TLS" ;;
        *) fail "sessions of the attribute repository use TLS" "the database answered: $sessions" ;;
        esac
    else
        fail "server with an attribute repository instance on PostgreSQL reaches health UP" "see server log below"
        tail -n 20 "$WORK/attribute-server.log"
    fi
    stop_server
    expect_no_reflection_errors "attribute repository lifecycle free of native reflection errors" \
        "$WORK/attribute-server.log"
    return
}

if [[ "${SMOKE_SKIP_DATABASE:-0}" = 1 ]]; then
    printf '\nSKIP  attribute repository instance on PostgreSQL (SMOKE_SKIP_DATABASE=1)\n'
elif docker info >/dev/null 2>&1; then
    attribute_repository_case
else
    fail "attribute repository instance on PostgreSQL" "docker is not available, set SMOKE_SKIP_DATABASE=1 to skip"
fi

# Fail-closed startup: no authentication configured and none explicitly allowed.
# The node must refuse to start, and that refusal must be clean, with no native
# reflection errors in the rollback and destroy path.
printf '\nVerifying fail-closed startup is clean\n'
timeout 60 "${SAPL[@]}" server --server.port="$PORT" \
    --io.sapl.pdp.embedded.pdpConfigType=DIRECTORY \
    --io.sapl.pdp.embedded.configPath="$POLICIES" \
    --io.sapl.pdp.embedded.policiesPath="$POLICIES" >"$WORK/failclosed.log" 2>&1
expect_no_reflection_errors "fail-closed startup free of native reflection errors" "$WORK/failclosed.log"

printf '\n%s\n' "----------------------------------------"
printf 'Result: %d passed, %d failed\n' "$PASS" "$FAIL"
[[ "$FAIL" -eq 0 ]]
