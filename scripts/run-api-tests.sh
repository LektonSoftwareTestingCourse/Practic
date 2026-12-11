#!/usr/bin/env bash
# One command: bash scripts/run-api-tests.sh

set -euo pipefail

usage() {
    echo "Usage: bash scripts/run-api-tests.sh [--skip-build] [--skip-faults] [--repeats 1|2|3]"
}

skip_build=false
skip_faults=false
repeats=1
while (($#)); do
    case "$1" in
        --skip-build) skip_build=true ;;
        --skip-faults) skip_faults=true ;;
        --repeats)
            if (($# < 2)) || [[ ! $2 =~ ^[1-3]$ ]]; then
                echo '--repeats must be 1, 2 or 3' >&2
                exit 2
            fi
            repeats=$2
            shift
            ;;
        -h|--help) usage; exit 0 ;;
        *) echo "Unknown argument: $1" >&2; usage >&2; exit 2 ;;
    esac
    shift
done

root=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
project=smp-practice5
compose=(docker compose --project-name "$project" --env-file "$root/.env.example"
    -f "$root/docker-compose.yaml" -f "$root/infra/compose.api-tests.yaml")
stack=(postgres rabbitmq gateway card-management switch authorization
    bin-lookup notification-service terminal-simulator merchant-acquirer transaction-logger)
urls=(-Dapi.gateway.url=http://localhost:18080 -Dapi.cards.url=http://localhost:18081
    -Dapi.switch.url=http://localhost:18082 -Dapi.auth.url=http://localhost:18083
    -Dapi.merchant.url=http://localhost:18084 -Dapi.logger.url=http://localhost:18088
    -Dapi.bin.url=http://localhost:18096 -Dapi.stub.url=http://localhost:18099)
output="$root/services/api-tests/target/run-artifacts"
owns_stack=false
failed=0

cleanup() {
    local status=$?
    trap - EXIT
    if "$owns_stack"; then
        "${compose[@]}" logs --no-color > "$output/compose.log" 2>&1 || status=1
        # Only remove volumes of the project created by THIS invocation.
        "${compose[@]}" down --volumes --remove-orphans || status=1
    fi
    if ((failed)); then status=1; fi
    exit "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

invoke_tests() {
    local label=$1
    shift
    local phase_reports="$output/$label"
    if ! mvn -B -f "$root/services/pom.xml" -Papi-tests verify "${urls[@]}" \
        "-Dapi.reportDirectory=$phase_reports" "$@"; then
        failed=1
    fi
    mkdir -p -- "$phase_reports"
    "${compose[@]}" logs --no-color > "$phase_reports/compose.log" 2>&1
}

wait_stack_health() {
    local timeout_seconds=${1:-240}
    local deadline=$((SECONDS + timeout_seconds))
    local ids_text states id status health
    local -a ids=() pending=()
    ids_text=$("${compose[@]}" ps --all --quiet "${stack[@]}")
    while IFS= read -r id; do
        if [[ -n $id ]]; then ids+=("$id"); fi
    done <<< "$ids_text"
    if ((${#ids[@]} != ${#stack[@]})); then
        echo 'Cannot inspect all dedicated stack containers' >&2
        return 1
    fi
    while true; do
        # Unlike compose --wait, allow unhealthy dependents to recover after a fault.
        states=$(docker inspect --format '{{.Id}} {{.State.Status}} {{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}' "${ids[@]}")
        pending=()
        while read -r id status health; do
            if [[ $status == exited || $status == dead ]]; then
                echo "Container $id stopped while waiting for stack health" >&2
                return 1
            fi
            if [[ $status != running || ( $health != none && $health != healthy ) ]]; then
                pending+=("$id:$status/$health")
            fi
        done <<< "$states"
        if ((${#pending[@]} == 0)); then return 0; fi
        if ((SECONDS >= deadline)); then
            echo "Stack health did not recover within ${timeout_seconds}s: ${pending[*]}" >&2
            return 1
        fi
        sleep 2
    done
}

restore_stack() {
    "${compose[@]}" up --detach "${stack[@]}"
    wait_stack_health
}

# Never attach to or remove a previously existing project, even with the same name.
existing=$("${compose[@]}" ps --all --quiet)
if [[ -n $existing ]]; then
    echo "Compose project $project already exists; inspect it manually before running." >&2
    exit 1
fi
# Preserve previous evidence instead of mixing reports from different runs.
if [[ -e $output ]]; then
    mv -- "$output" "$output-$(date +%Y%m%d-%H%M%S)-$$"
fi
mkdir -p -- "$output"
# These exports affect only this script and its children, not the caller's environment.
export API_RATE_CAPACITY=1000 API_RATE_REFILL=1000
export API_AUTH_CARDS_URL=http://card-management:8080
up=(up --detach)
if ! "$skip_build"; then up+=(--build); fi
owns_stack=true
"${compose[@]}" "${up[@]}" "${stack[@]}"
wait_stack_health
for ((run = 1; run <= repeats; run++)); do
    invoke_tests "baseline-$run"
done

if ! "$skip_faults"; then
    for fault in switch:switch-down authorization:auth-down card-management:cards-down \
        rabbitmq:broker-down postgres:database-down; do
        service=${fault%%:*}
        tag=${fault#*:}
        "${compose[@]}" stop "$service"
        invoke_tests "$tag" -Dtest=FaultApiTest -Dapi.excludedGroups=none "-Dgroups=$tag"
        restore_stack
    done
    "${compose[@]}" up --detach --wait card-stub
    export API_AUTH_CARDS_URL=http://card-stub:8080
    "${compose[@]}" up --detach --no-deps --force-recreate authorization
    wait_stack_health
    invoke_tests technical-stub -Dtest=TechnicalDeclinesApiTest -Dapi.excludedGroups=none -Dgroups=technical-stub
    "${compose[@]}" stop postgres
    invoke_tests stub-database-down -Dtest=TechnicalDeclinesApiTest -Dapi.excludedGroups=none -Dgroups=stub-database-down
    restore_stack
    export API_RATE_CAPACITY=1 API_RATE_REFILL=1
    "${compose[@]}" up --detach --no-deps --force-recreate gateway
    wait_stack_health
    invoke_tests rate-limit -Dtest=FaultApiTest -Dapi.excludedGroups=none -Dgroups=rate-limit
fi
