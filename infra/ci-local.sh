#!/bin/sh
# Run what CI runs, locally — added 2026-12-17.
#
# WHY THIS EXISTS, AND WHAT IT IS NOT.
#
# GitHub Actions stopped accepting jobs on 2026-12-15: every check fails in two
# seconds with "recent account payments have failed or your spending limit needs
# to be increased". Work continues on branches, but "I verified it locally" was
# an ad-hoc claim meaning something slightly different each time it was made.
# This makes it one defined thing, mirroring .github/workflows/build.yml step
# for step so the two cannot drift apart silently.
#
# **IT IS NOT A SUBSTITUTE FOR CI, AND NOTHING MAY BE MERGED ON ITS SAY-SO.**
# CLAUDE.md rule 11 is explicit: a pull request merges only on a green check
# that was actually read, and a check that cannot run is not a green one. The
# difference is not pedantry - CI builds the MERGE RESULT, where this builds the
# working tree, and those differ exactly when main has moved since the branch
# was cut. That is the one case where a green branch still breaks main.
#
# So: run this before pushing, to find what CI would have found. Then wait for
# CI anyway.
#
#   sh infra/ci-local.sh            # everything
#   sh infra/ci-local.sh backend    # just the Maven half
#   sh infra/ci-local.sh frontend   # just the two Angular suites
set -u

WHAT="${1:-all}"
ROOT=$(CDPATH='' cd -- "$(dirname -- "$0")/.." && pwd)
cd "$ROOT" || exit 1

FAILED=''
step() { printf '\n=== %s ===\n' "$1"; }
note() { printf '    %s\n' "$1"; }

if [ "$WHAT" = all ] || [ "$WHAT" = backend ]; then
    step 'backend (Maven) — ./mvnw -B --no-transfer-progress verify'
    # `verify`, not `test`, because that is what CI runs: it is a superset, and
    # a build that passes `test` can still fail `verify`.
    if ./mvnw -B --no-transfer-progress verify; then
        note 'backend OK'
    else
        note 'backend FAILED'
        FAILED="$FAILED backend"
    fi
fi

if [ "$WHAT" = all ] || [ "$WHAT" = frontend ]; then
    for app in client dashboard; do
        step "frontend ($app) — npm ci, npm test, npm run build"
        # `npm run build` is the PRODUCTION build in both apps, which is the
        # configuration carrying the bundle budgets - a budget ERROR fails it,
        # and that is the only reason building here asserts anything (v12.7).
        if ( cd "frontend/$app" \
             && npm ci \
             && npm test -- --watch=false \
             && npm run build ); then
            note "frontend ($app) OK"
        else
            note "frontend ($app) FAILED"
            FAILED="$FAILED frontend-$app"
        fi
    done
fi

printf '\n'
if [ -n "$FAILED" ]; then
    printf 'FAILED:%s\n' "$FAILED"
    exit 1
fi
printf 'All local checks passed — which is NOT a green CI check.\n'
printf 'Rule 11 still applies: nothing merges without reading a real one.\n'
