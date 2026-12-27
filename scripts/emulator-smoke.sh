#!/usr/bin/env bash
# Synthetic Android emulator smoke. Never use against a physical phone.
set -euo pipefail
SERIAL="${ANDROID_SERIAL:-$(adb devices | awk '/^emulator-[0-9]+[[:space:]]+device$/{print $1; exit}')}"
[[ "$SERIAL" =~ ^emulator-[0-9]+$ ]] || { echo 'Refusing: a synthetic emulator is required.' >&2; exit 2; }
ADB=(adb -s "$SERIAL")
"${ADB[@]}" wait-for-device
# A device serial alone is not evidence of virtualization.
QEMU=$("${ADB[@]}" shell getprop ro.kernel.qemu | tr -d '\r')
if [[ "$QEMU" != 1 ]]; then
    QEMU=$("${ADB[@]}" shell getprop ro.boot.qemu | tr -d '\r')
fi
[[ "$QEMU" == 1 ]] || { echo 'Refusing role mutation on a non-emulated device.' >&2; exit 2; }
PKG=com.darkline.phone
APK=app/build/outputs/apk/debug/app-debug.apk
[[ -s "$APK" ]] || { echo 'Build debug first.' >&2; exit 2; }
USER_ID=$("${ADB[@]}" shell am get-current-user | tr -d '\r')
[[ "$USER_ID" =~ ^[0-9]+$ ]] || { echo 'Could not identify emulator user.' >&2; exit 2; }
ROLE_HELP=$(timeout 10s "${ADB[@]}" shell cmd role help 2>/dev/null || true)

# Android 10 has add-role-holder but no get-role-holders. Read exact holder and
# user fields from its RoleUserState dump instead of matching a package anywhere.
role_is_held() {
    local role=$1 output
    if grep -q 'get-role-holders' <<<"$ROLE_HELP"; then
        output=$(timeout 10s "${ADB[@]}" shell cmd role get-role-holders --user "$USER_ID" "$role" 2>/dev/null) || return 1
        awk -v pkg="$PKG" '
            BEGIN { RS="[;\r\n]" }
            { gsub(/^[[:space:]]+|[[:space:]]+$/, ""); if ($0 == pkg) held=1 }
            END { exit !held }
        ' <<<"$output"
    else
        output=$(timeout 10s "${ADB[@]}" shell dumpsys role 2>/dev/null) || return 1
        awk -v user="$USER_ID" -v role="$role" -v pkg="$PKG" '
            {
                gsub(/^[[:space:]]+|[[:space:]]+$/, "")
                if ($0 ~ /^user_id[[:space:]]*[:=]/) {
                    sub(/^user_id[[:space:]]*[:=][[:space:]]*/, "")
                    rightUser=($0 == user); rightRole=0
                } else if ($0 ~ /^name[[:space:]]*[:=]/) {
                    sub(/^name[[:space:]]*[:=][[:space:]]*/, "")
                    rightRole=(rightUser && $0 == role)
                } else if ($0 ~ /^holders[[:space:]]*[:=]/) {
                    sub(/^holders[[:space:]]*[:=][[:space:]]*/, "")
                    if (rightRole && $0 == pkg) held=1
                }
            }
            END { exit !held }
        ' <<<"$output"
    fi
}

grant_role() {
    local role=$1 attempt wait_secs result code
    # RoleController on Android 10 can finish after the shell's 5-second callback timeout.
    # A nonzero shell result is never enough to pass: the actual role must be observed.
    for attempt in 1 2 3; do
        if role_is_held "$role"; then
            printf 'Verified exact role holder: user=%s %s -> %s\n' "$USER_ID" "$role" "$PKG"
            return 0
        fi
        code=0
        result=$(timeout 18s "${ADB[@]}" shell cmd role add-role-holder --user "$USER_ID" "$role" "$PKG" 2>&1) || code=$?
        if [[ -n "$result" ]]; then printf '%s\n' "$result"; fi
        if [[ "$code" -ne 0 && "$code" -ne 124 ]] && ! grep -q 'TimeoutException' <<<"$result"; then
            printf 'Role assignment rejected: %s (exit %s)\n' "$role" "$code" >&2
            break
        fi
        printf 'Waiting for role %s (attempt %s/3, shell exit %s)\n' "$role" "$attempt" "$code"
        for wait_secs in 1 2 3 4 5 6 7 8; do
            sleep 1
            if role_is_held "$role"; then
                printf 'Verified exact role holder: user=%s %s -> %s\n' "$USER_ID" "$role" "$PKG"
                return 0
            fi
        done
    done
    "${ADB[@]}" shell dumpsys role >&2 || true
    "${ADB[@]}" logcat -d -s RoleManagerService RoleControllerService RoleControllerManager AndroidRuntime >&2 || true
    printf 'FAIL: %s never verified as holder of %s (user %s).\n' "$PKG" "$role" "$USER_ID" >&2
    return 1
}

"${ADB[@]}" install -r "$APK"
"${ADB[@]}" shell am force-stop "$PKG"
"${ADB[@]}" logcat -c
"${ADB[@]}" shell am start -W -n "$PKG/.ui.MainActivity"
ACTIVITIES=$("${ADB[@]}" shell dumpsys activity activities)
grep -qE '(mResumedActivity|topResumedActivity).*com\.darkline\.phone/' <<<"$ACTIVITIES"
# A synthetic role assignment via Android's shell is confined to this verified emulator.
grant_role android.app.role.DIALER
grant_role android.app.role.CALL_SCREENING
# Recheck both; granting one must not have removed the other.
role_is_held android.app.role.DIALER
role_is_held android.app.role.CALL_SCREENING
"${ADB[@]}" shell am start -W -n "$PKG/.ui.MainActivity"
"${ADB[@]}" shell rm -f /sdcard/darkline-smoke.xml
VISIBLE=false
for attempt in 1 2 3; do
    if timeout 20s "${ADB[@]}" shell uiautomator dump /sdcard/darkline-smoke.xml >/dev/null 2>&1; then
        XML=$(timeout 10s "${ADB[@]}" shell cat /sdcard/darkline-smoke.xml 2>/dev/null || true)
        if grep -qiE 'com\.darkline\.phone' <<<"$XML" && grep -qiE 'DarkLine|Недавние|Recent' <<<"$XML"; then
            VISIBLE=true
            break
        fi
    fi
    sleep 2
done
[[ "$VISIBLE" == true ]] || { echo 'FAIL: app UI could not be confirmed.' >&2; exit 1; }
# No outgoing, emergency or genuine external calls. Telephony signaling integration
# is separately tested by a staffed emulator/PBX session.
RUNTIME_LOG=$("${ADB[@]}" logcat -d -s AndroidRuntime:E)
if grep -q 'FATAL EXCEPTION' <<<"$RUNTIME_LOG"; then
    printf '%s\n' "$RUNTIME_LOG"
    exit 1
fi
printf 'App launch, visible UI and verified DIALER/CALL_SCREENING roles passed on %s\n' "$SERIAL"
