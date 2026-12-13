#!/usr/bin/env bash
# Apply docs/kafka-events.md's retention to the RUNNING topics -- TASK-214.
#
# WHY A SCRIPT AND NOT JUST THE NewTopic CONFIG. Kafka applies a topic config
# only at CREATION. Adding `.config(TopicConfig.RETENTION_MS_CONFIG, ...)` to
# the NewTopic beans -- which TASK-214 also did -- fixes a FRESH environment and
# leaves every existing topic exactly as it was. Measured on the running broker
# before this script: `kafka-configs --describe` printed "Dynamic configs for
# topic order-events are:" and nothing, for all twelve topics, so the broker
# default log.retention.hours=168 applied to every one of them -- seven days.
#
# Three of the six event topics matched the document by coincidence. The two
# that mattered: `audit-events` is the audit trail and kept a fifty-second of
# its stated year, and EVERY dead-letter topic kept 7 days where the document
# says 30 -- so a parked business event, alertable under TASK-152 precisely
# because it never took effect, was deleted a week later whether or not anyone
# had looked at it.
#
# THE VALUES MIRROR com.ministore.common.kafka.TopicRetention, which is the
# source of truth the services read; TopicDeclarationTest asserts that class
# against the document. They are repeated here because a shell script cannot
# call Java, and the duplication is the reason this file says where the
# original is.
#
# Idempotent: --alter --add-config overwrites, so re-running changes nothing.
#
# Usage:  bash infra/kafka/apply-retention.sh [--verify-only]

set -u

DOCKER="${DOCKER:-/c/Program Files/Docker/Docker/resources/bin/docker.exe}"
KAFKA="${KAFKA_CONTAINER:-ministore-kafka}"
BOOTSTRAP="${BOOTSTRAP:-localhost:9092}"
export MSYS_NO_PATHCONV=1

DAY_MS=86400000
SEVEN_DAYS=$((7 * DAY_MS))
THIRTY_DAYS=$((30 * DAY_MS))
ONE_YEAR=$((365 * DAY_MS))

retention_for() {
    case "$1" in
        *.dlt)                                        echo "$THIRTY_DAYS" ;;
        customer-events|product-events|inventory-events) echo "$SEVEN_DAYS" ;;
        order-events|payment-events)                  echo "$THIRTY_DAYS" ;;
        audit-events)                                 echo "$ONE_YEAR" ;;
        *)                                            echo "" ;;
    esac
}

kafka_configs() {
    "$DOCKER" exec "$KAFKA" /opt/kafka/bin/kafka-configs.sh \
        --bootstrap-server "$BOOTSTRAP" --entity-type topics "$@"
}

topics() {
    "$DOCKER" exec "$KAFKA" /opt/kafka/bin/kafka-topics.sh \
        --bootstrap-server "$BOOTSTRAP" --list 2>/dev/null \
        | tr -d '\r' | grep -vE '^__' | sort
}

VERIFY_ONLY="${1:-}"

if [ "$VERIFY_ONLY" != "--verify-only" ]; then
    echo "Applying retention..."
    for topic in $(topics); do
        want=$(retention_for "$topic")
        if [ -z "$want" ]; then
            echo "  SKIPPED $topic - no retention specified; add it to docs/kafka-events.md"
            continue
        fi
        if kafka_configs --entity-name "$topic" --alter \
               --add-config "retention.ms=$want" >/dev/null 2>&1; then
            echo "  $topic -> $want"
        else
            echo "  FAILED $topic"
        fi
    done
    echo
fi

# READ BACK FROM THE BROKER, NOT FROM THIS SCRIPT. TASK-214's expected result
# asks for exactly that: a declaration proves what was asked for, and only the
# broker knows what took.
echo "Verifying against the broker:"
FAILED=0
for topic in $(topics); do
    want=$(retention_for "$topic")
    [ -z "$want" ] && continue
    got=$(kafka_configs --entity-name "$topic" --describe 2>/dev/null \
        | tr -d '\r' | grep -oE 'retention\.ms=[0-9]+' | head -1 | cut -d= -f2)
    if [ "$got" = "$want" ]; then
        printf '  %-24s %s ms  (%s days)\n' "$topic" "$got" "$((got / DAY_MS))"
    else
        printf '  %-24s MISMATCH: broker=%s want=%s\n' "$topic" "${got:-<unset>}" "$want"
        FAILED=1
    fi
done

exit "$FAILED"
