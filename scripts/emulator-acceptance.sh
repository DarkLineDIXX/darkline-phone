#!/usr/bin/env bash
# Internal acceptance only; every optional suite is explicitly enabled.
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$root"
mkdir -p app/build/acceptance
# Basic compile, instrumentation, role and UI verification are mandatory.
./gradlew --no-daemon :app:assembleDebug :app:connectedDebugAndroidTest
bash scripts/emulator-smoke.sh
mkdir -p app/build/sip-test/baseline
cp -a app/build/outputs/androidTest-results app/build/sip-test/baseline/
# Privacy regressions must actually execute, not be counted among gated skips.
rm -rf -- app/build/acceptance/baseline-privacy
python3 -B scripts/sdk-source/baseline-privacy-evidence.py --baseline app/build/sip-test/baseline --output app/build/acceptance/baseline-privacy
# A failure in one independent suite must not hide a failure (or pass) in the next.
# All statuses, including process death and visual capture, remain blocking.
rc=0
run_suite() {
    local name="$1"; shift
    local result=0
    "$@" || result=$?
    printf '%s=%s\n' "$name" "$result" | tee -a app/build/acceptance/status.txt
    if [[ "$result" != 0 ]]; then rc=1; fi
}
: > app/build/acceptance/status.txt
run_suite ui env DARKLINE_SYNTHETIC_UI=1 bash scripts/ui-test/run.sh
run_suite backup env DARKLINE_SYNTHETIC_BACKUP_RESTART=1 bash scripts/backup-test/run.sh
run_suite sip bash scripts/sip-test/run.sh
exit "$rc"
