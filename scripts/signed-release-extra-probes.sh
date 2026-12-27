# Sourced only by signed-apk-emulator-smoke's exact disposable source smoke.
# Only synthetic role changes, app preference and diagnostic fictional dial UI.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true && "$SERIAL" =~ ^emulator-[0-9]+$ ]]
[[ "$PKG" == com.darkline.phone && "$USER_ID" == 0 ]]
[[ "$("${ADB[@]}" shell getprop ro.kernel.qemu | tr -d '\r')" == 1 || "$("${ADB[@]}" shell getprop ro.boot.qemu | tr -d '\r')" == 1 ]]
test -n "$DLP_SIGNED_APK"
uihelper="$PWD/release-approval/scripts/signed-release-ui-probe.py"
test -s "$uihelper"
probe_dir="$RUNNER_TEMP/dlp-signed-ui-${DLP_SIGNED_API:?}"
mkdir -m 700 "$probe_dir"
xml="$probe_dir/ui.xml"
remote=/sdcard/dlp-signed-probe.xml
dump_ui() {
    local i
    for i in 1 2 3; do
        "${ADB[@]}" shell rm -f "$remote" >/dev/null 2>&1 || return 1
        if timeout 20s "${ADB[@]}" shell uiautomator dump "$remote" >/dev/null 2>&1 &&
           timeout 10s "${ADB[@]}" exec-out cat "$remote" > "$xml" && test -s "$xml"; then return 0; fi
        sleep 1
    done
    return 1
}
await_query() {
    local i answer
    for i in 1 2 3 4 5; do
        if dump_ui && answer=$(python3 -B "$uihelper" "$1" "$xml" "${@:2}" 2>/dev/null); then
            printf '%s\n' "$answer";return 0
        fi
        sleep 1
    done
    echo "Signed UI expectation not observed: $*" >&2;return 1
}
tap_label() {
    local xy
    xy=$(await_query click "$@")
    local x y;read -r x y <<<"$xy"
    [[ "$x" =~ ^[0-9]+$ && "$y" =~ ^[0-9]+$ ]]
    "${ADB[@]}" shell input tap "$x" "$y"
}
launch_clean() {
    "${ADB[@]}" shell am force-stop "$PKG"
    "${ADB[@]}" shell am start -W -f 0x10008000 -n "$PKG/.ui.MainActivity" >/dev/null
}
# Role absence must be positively observed. A query failure or missing role
# record is not a successful revocation.
role_absent() {
    local role="$1" output
    if grep -q 'get-role-holders' <<<"$ROLE_HELP"; then
        output=$(timeout 10s "${ADB[@]}" shell cmd role get-role-holders --user "$USER_ID" "$role" 2>/dev/null) || return 1
        awk -v pkg="$PKG" 'BEGIN{RS="[;\r\n]"}{gsub(/^[[:space:]]+|[[:space:]]+$/,"");if($0==pkg) held=1}END{exit held?1:0}' <<<"$output"
    else
        output=$(timeout 10s "${ADB[@]}" shell dumpsys role 2>/dev/null) || return 1
        awk -v user="$USER_ID" -v role="$role" -v pkg="$PKG" '
            {gsub(/^[[:space:]]+|[[:space:]]+$/,"")
             if($0~/^user_id[[:space:]]*[:=]/){sub(/^user_id[[:space:]]*[:=][[:space:]]*/,"");rightUser=($0==user);rightRole=0}
             else if($0~/^name[[:space:]]*[:=]/){sub(/^name[[:space:]]*[:=][[:space:]]*/,"");rightRole=(rightUser&&$0==role);if(rightRole)found=1}
             else if($0~/^holders[[:space:]]*[:=]/){sub(/^holders[[:space:]]*[:=][[:space:]]*/,"");if(rightRole&&$0==pkg)held=1}}
            END{exit(found&&!held)?0:1}' <<<"$output"
    fi
}
for role in android.app.role.DIALER android.app.role.CALL_SCREENING; do
    role_is_held "$role"
    rc=0;timeout 18s "${ADB[@]}" shell cmd role remove-role-holder --user "$USER_ID" "$role" "$PKG" > "$probe_dir/role-command.txt" 2>&1 || rc=$?
    for wait in 1 2 3 4 5 6 7 8 9 10; do
        if role_absent "$role"; then break; fi;sleep 1
    done
    role_absent "$role"
done
launch_clean
await_query present "Make DarkLine your phone app" "Назначьте DarkLine приложением телефона"
role_absent android.app.role.DIALER
role_absent android.app.role.CALL_SCREENING
grant_role android.app.role.DIALER
grant_role android.app.role.CALL_SCREENING
role_is_held android.app.role.DIALER
role_is_held android.app.role.CALL_SCREENING
echo "Signed release: revoked both roles, launched without role, reacquired both."
goto_setting() {
    launch_clean || return 1
    tap_label "Settings" "Настройки" || return 1
    tap_label "Phone preferences" "Параметры телефона" || return 1
    tap_label "Sound, vibration and appearance" "Звук, вибрация и оформление" || return 1
    local dims w h i answer
    dims=$("${ADB[@]}" shell wm size | tr -d '\r' | awk '/size:/{d=$NF} END{print d}')
    [[ "$dims" =~ ^[0-9]+x[0-9]+$ ]];w=${dims%x*};h=${dims#*x}
    for i in 1 2 3 4; do
        if dump_ui && answer=$(python3 -B "$uihelper" setting "$xml" "Vibrate on connection" "Вибрация при соединении" 2>/dev/null); then printf '%s\n' "$answer";return 0;fi
        "${ADB[@]}" shell input swipe "$((w/2))" "$((h*3/4))" "$((w/2))" "$((h/4))" 450
        sleep 1
    done
    echo "Synthetic vibration setting not found" >&2;return 1
}
row=$(goto_setting);read -r x y before <<<"$row"
[[ "$before" == true || "$before" == false ]]
expected=true;[[ "$before" == true ]] && expected=false
"${ADB[@]}" shell input tap "$x" "$y"
row=$(await_query setting "Vibrate on connection" "Вибрация при соединении");read -r x y now <<<"$row"
[[ "$now" == "$expected" ]]
installed_hash() {
    local p line
    p=$("${ADB[@]}" shell pm path "$PKG" | tr -d '\r')
    [[ "$p" =~ ^package:/[^[:space:]]+/base\.apk$ ]]
    line=$("${ADB[@]}" shell sha256sum "${p#package:}" | tr -d '\r')
    [[ "$line" =~ ^[0-9a-f]{64}[[:space:]]+ ]]
    printf '%s\n' "${line%% *}"
}
signed_sha=$(sha256sum "$DLP_SIGNED_APK" | cut -d' ' -f1)
[[ "$(installed_hash)" == "$signed_sha" ]]
"${ADB[@]}" shell am force-stop "$PKG"
"${ADB[@]}" install -r "$DLP_SIGNED_APK" | grep -Fx 'Success'
[[ "$(installed_hash)" == "$signed_sha" ]]
role_is_held android.app.role.DIALER
role_is_held android.app.role.CALL_SCREENING
row=$(goto_setting);read -r x y retained <<<"$row"
[[ "$retained" == "$expected" ]]
reinstall_state="$retained"
echo "Signed release: actual UI vibration setting retained after same-version reinstall."
# Reject a different signer of the exact same package/version, not merely
# a downgrade or a different app. The prior source-bound debug APK is local.
debug=app/build/outputs/apk/debug/app-debug.apk
test -s "$debug";tool="$ANDROID_HOME/build-tools/36.0.0"
sbad=$("$tool/aapt2" dump badging "$DLP_SIGNED_APK" | grep '^package:')
dbad=$("$tool/aapt2" dump badging "$debug" | grep '^package:')
[[ "$sbad" == *"name='com.darkline.phone'"* && "$dbad" == *"name='com.darkline.phone'"* ]]
sv=$(sed -n "s/.*versionCode='\([^']*\)'.*/\1/p" <<<"$sbad");dv=$(sed -n "s/.*versionCode='\([^']*\)'.*/\1/p" <<<"$dbad")
[[ "$sv" =~ ^[0-9]+$ && "$sv" == "$dv" ]]
cert() { "$tool/apksigner" verify --print-certs "$1" | sed -n 's/^Signer #1 certificate SHA-256 digest: //p' | tr 'A-F' 'a-f'; }
sc=$(cert "$DLP_SIGNED_APK");dc=$(cert "$debug")
[[ "$sc" =~ ^[0-9a-f]{64}$ && "$dc" =~ ^[0-9a-f]{64}$ && "$sc" != "$dc" ]]
rc=0;resp=$("${ADB[@]}" install -r "$debug" 2>&1) || rc=$?
[[ "$rc" != 0 && "$resp" == *INSTALL_FAILED_UPDATE_INCOMPATIBLE* ]]
[[ "$(installed_hash)" == "$signed_sha" ]]
row=$(goto_setting);read -r x y retained <<<"$row"
[[ "$retained" == "$expected" ]]
wrong_state="$retained"
# Restore the original synthetic setting to avoid silently changing test state.
"${ADB[@]}" shell input tap "$x" "$y"
row=$(await_query setting "Vibrate on connection" "Вибрация при соединении");read -r _ _ restored <<<"$row"
[[ "$restored" == "$before" ]]
echo "Signed release: wrong-signature same-version debug reinstall rejected, signed package and marker retained."
# Diagnostic ordinary keyguard visibility only. No SIM/SIP call or notification
# is generated, so this must never be reported as in-call redaction coverage.
keyguard_probe() {
    local p=246802 n=2025550100
    "${ADB[@]}" shell am start -W -a android.intent.action.DIAL -d "tel:$n" -n "$PKG/.ui.MainActivity" >/dev/null || return 1
    await_query present "$n" >/dev/null || return 1
    "${ADB[@]}" shell locksettings set-pin "$p" >/dev/null 2>&1 || return 1
    DLP_TEST_PIN_SET=1
    "${ADB[@]}" shell input keyevent 223 >/dev/null || return 1
    sleep 1
    "${ADB[@]}" shell input keyevent 224 >/dev/null || return 1
    sleep 2
    local trust policy
    trust=$("${ADB[@]}" shell dumpsys trust) || return 1
    policy=$("${ADB[@]}" shell dumpsys window policy) || return 1
    # Explicit positive keyguard evidence. If a platform dump differs it is
    # unverified rather than inferred from screen-off or an absent app.
    grep -Eiq 'deviceLocked[=:[:space:]]+(true|1)' <<<"$trust" ||
    grep -Eiq '(mShowingLockscreen|mKeyguardShowing|isStatusBarKeyguard)[=:[:space:]]+true' <<<"$policy" || return 1
    dump_ui || return 1
    python3 -B "$uihelper" hidden "$xml" "$n" || return 1
}
DLP_TEST_PIN_SET=0
keyguard=false
if keyguard_probe; then keyguard=true; fi
if [[ "$DLP_TEST_PIN_SET" == 1 ]]; then
    "${ADB[@]}" shell locksettings clear --old 246802 >/dev/null 2>&1 || { echo "Failed to clear synthetic emulator PIN" >&2;exit 1; }
fi
"${ADB[@]}" shell rm -f "$remote" >/dev/null 2>&1 || true
rm -f "$xml" "$probe_dir/role-command.txt"
python3 -B - "$probe_dir/extra.json" "$signed_sha" "$keyguard" "$before" "$expected" "$reinstall_state" "$wrong_state" "$restored" <<'PY'
import json,os,pathlib,sys
p,h,keyguard,before,changed,reinstalled,wrong,restored=sys.argv[1:];out=pathlib.Path(p)
with out.open("x") as f:json.dump({"source_commit":os.environ["SOURCE_SHA"],"api":os.environ["DLP_SIGNED_API"],"signed_apk_sha256":h,
"role_revoke_reacquire_verified":True,"launcher_without_roles_verified":True,
"same_version_signed_reinstall_setting_persisted":True,"wrong_signature_same_version_rejected":True,
"installed_signed_apk_hash_verified":True,"synthetic_ordinary_dial_keyguard_hidden":keyguard=="true",
"vibration_setting_marker":{"before":before,"changed":changed,"after_same_version_reinstall":reinstalled,"after_wrong_signature_attempt":wrong,"restored":restored},
"in_call_lock_screen_redaction_verified":False,"higher_version_update_verified":False,"physical_device_runtime_verified":False},f)
PY
