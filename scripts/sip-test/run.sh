#!/usr/bin/env bash
# Run only on a fresh, dedicated Linux Android emulator runner (not on real phones).
set -Eeuo pipefail
cd "$(dirname "$0")/../.."
command -v asterisk >/dev/null || { echo 'Install the Ubuntu asterisk package first.' >&2; exit 1; }
command -v adb >/dev/null
[[ "${GITHUB_ACTIONS:-}" == true || "${DARKLINE_DISPOSABLE_EMULATOR:-}" == 1 ]] || { echo 'Use only a disposable emulator runner; explicit opt-in required.' >&2; exit 1; }
command -v iptables >/dev/null
command -v ip6tables >/dev/null
command -v ss >/dev/null
command -v dpkg-query >/dev/null
sudo -n true
[[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 || "$(adb shell getprop ro.boot.qemu | tr -d '\r')" == 1 ]] || { echo 'Refusing non-emulator target.' >&2; exit 1; }
root=$(mktemp -d /tmp/darkline-sip.XXXXXX)
logdir="${SIP_TEST_LOG_DIR:-app/build/sip-test}"
mkdir -p "$logdir"
logdir=$(realpath "$logdir")
mkdir -p "$root"/{etc,run,lib,db,spool,log,share/documentation,share/documentation/thirdparty,share/sounds/en}
# Asterisk 22's configuration framework requires its installed XML documentation
# even at startup. An empty AST_DATA_DIR aborts Stasis initialization. Copy only
# read-only, package-owned documentation assets, never the host PBX configuration.
mapfile -t docs < <(dpkg-query -L asterisk asterisk-modules 2>/dev/null | grep -E '/documentation/((thirdparty/)?[^/]+-[[:alpha:]]{2}_[[:alpha:]]{2}\.xml|appdocsxml\.dtd)$' | sort -u)
for doc in "${docs[@]}"; do
  [[ -f "$doc" && -r "$doc" ]] || continue
  suffix=${doc#*/documentation/}
  install -m 0444 "$doc" "$root/share/documentation/$suffix"
done
if [[ ! -s "$root/share/documentation/core-en_US.xml" ]]; then
  echo 'Missing packaged Asterisk core-en_US.xml; refusing to launch with incomplete runtime assets.' >&2
  exit 1
fi
# Generate a deterministic single-purpose 997 Hz test signal (not music) as valid PCM16 WAV.
# Asterisk decodes and sends the file over real RTP; the Android app never sees the file itself.
python3 - "$root/share/sounds/en/dlp-fixture-tone.wav" <<'WAV'
import math, struct, sys, wave
rate=8000
with wave.open(sys.argv[1], 'wb') as w:
    w.setparams((1,2,rate,0,'NONE','not compressed'))
    # 25 seconds, periodic 997 Hz sine with safe level and no external source.
    w.writeframes(b''.join(struct.pack('<h', round(4500*math.sin(2*math.pi*997*i/rate))) for i in range(rate*25)))
WAV
conf="$root/etc/asterisk.conf"
module=$(find /usr/lib -type f -name chan_pjsip.so -print -quit)
[[ -n "$module" ]] || { echo 'Asterisk PJSIP module missing' >&2; exit 1; }
cp scripts/sip-test/{pjsip,extensions,rtp,modules}.conf "$root/etc/"
cat > "$conf" <<CONFIG
[directories]
astetcdir => $root/etc
astmoddir => $(dirname "$module")
astvarlibdir => $root/lib
astdbdir => $root/db
astkeydir => $root/lib
astdatadir => $root/share
astagidir => $root/lib
astspooldir => $root/spool
astrundir => $root/run
astlogdir => $root/log
[options]
verbose = 4
[files]
astctlpermissions = 0600
astctl = asterisk.ctl
CONFIG
pbx_pid= control_pid= in_tcp= in_rtp= out4= out6= pbx_uid= user_created=
pbx_user="dlpsip_$$_${RANDOM}"
rule="darkline-sip-test-$$"
# GitHub checkout directories may not be traversable by the unique PBX user.
# A fixed argv-only shell enters its own runtime cwd, then replaces itself with exec.
pbx_exec(){ sudo -n -u "$pbx_user" sh -c 'cd "$1" && shift && exec "$@"' sh "$root/run" "$@"; }
cleanup(){
  local status=$?
  trap - EXIT
  set +e
  [[ -z "$control_pid" ]] || kill "$control_pid" 2>/dev/null
  if [[ -n "$pbx_pid" ]]; then
    pbx_exec asterisk -C "$conf" -rx 'core stop now' >/dev/null 2>&1
    # Only processes belonging to the unique disposable PBX UID, never the normal Asterisk service.
    sudo -n pkill -TERM -u "$pbx_uid" 2>/dev/null
    sudo -n pkill -KILL -u "$pbx_uid" 2>/dev/null
    kill "$pbx_pid" 2>/dev/null
  fi
  [[ -z "$control_pid" ]] || wait "$control_pid" 2>/dev/null
  [[ -z "$pbx_pid" ]] || wait "$pbx_pid" 2>/dev/null
  [[ -z "$out6" ]] || sudo -n ip6tables -D OUTPUT -m owner --uid-owner "$pbx_uid" ! -o lo -m comment --comment "$rule" -j REJECT
  [[ -z "$out4" ]] || sudo -n iptables -D OUTPUT -m owner --uid-owner "$pbx_uid" ! -o lo -m comment --comment "$rule" -j REJECT
  [[ -z "$in_rtp" ]] || sudo -n iptables -D INPUT ! -i lo -p udp --dport 22000:22020 -m comment --comment "$rule" -j DROP
  [[ -z "$in_tcp" ]] || sudo -n iptables -D INPUT ! -i lo -p tcp --dport 15060:15061 -m comment --comment "$rule" -j DROP
  if [[ -n "$user_created" ]]; then sudo -n userdel "$pbx_user"; fi
  sudo -n chown -R "$(id -u):$(id -g)" "$root"
  rm -rf -- "$root"
  exit "$status"
}
trap cleanup EXIT
# A dedicated unprivileged fixture UID cannot use any non-loopback network interface,
# including external DNS or RTP. Leave the package's normal Asterisk user untouched.
sudo -n useradd --system --no-create-home --shell /usr/sbin/nologin "$pbx_user"; user_created=1
pbx_uid=$(id -u "$pbx_user")
sudo -n chown -R "$pbx_uid" "$root"
sudo -n iptables -I OUTPUT 1 -m owner --uid-owner "$pbx_uid" ! -o lo -m comment --comment "$rule" -j REJECT; out4=1
sudo -n ip6tables -I OUTPUT 1 -m owner --uid-owner "$pbx_uid" ! -o lo -m comment --comment "$rule" -j REJECT; out6=1
sudo -n iptables -I INPUT 1 ! -i lo -p tcp --dport 15060:15061 -m comment --comment "$rule" -j DROP; in_tcp=1
sudo -n iptables -I INPUT 1 ! -i lo -p udp --dport 22000:22020 -m comment --comment "$rule" -j DROP; in_rtp=1
pbx_exec asterisk -C "$conf" -f -g -vv > "$logdir/pbx.log" 2>&1 & pbx_pid=$!
for n in $(seq 1 30); do
  if ! kill -0 "$pbx_pid" 2>/dev/null; then cat "$logdir/pbx.log"; exit 1; fi
  if pbx_exec asterisk -C "$conf" -rx 'pjsip show endpoint dlp-fixture' > "$logdir/endpoint.txt" 2>/dev/null && grep -q 'dlp-fixture' "$logdir/endpoint.txt" && ! grep -q 'Unable to find' "$logdir/endpoint.txt"; then break; fi
  sleep 1
done
# Capture full CLI output before grep; grep -q in a pipeline can SIGPIPE Asterisk/tee under pipefail.
pbx_exec asterisk -C "$conf" -rx 'pjsip show endpoint dlp-fixture' > "$logdir/endpoint.txt"
grep -q 'fixture-tcp' "$logdir/endpoint.txt"
# Packet header statistics only (synthetic fixture); no SIP payload or audio dumps.
pbx_exec asterisk -C "$conf" -rx 'rtp set debug on' > "$logdir/rtp-debug.txt"
# Verify the actual signalling socket (not merely its configuration).
ss -H -ltn '( sport = :15060 )' | tee "$logdir/signalling-listener.txt" | awk '$4 != "127.0.0.1:15060" {bad=1} {n++} END {exit (bad || !n)}'
python3 scripts/sip-test/control.py "$conf" "$pbx_user" > "$logdir/controller.log" 2>&1 & control_pid=$!
# Fail if loopback control is not listening, before Android instrumentation begins.
python3 - <<'PY'
import socket,time
for attempt in range(30):
    try:
        with socket.create_connection(('127.0.0.1',15061),2) as s:
            s.sendall(b'idle\n'); assert s.makefile().readline().strip() == 'OK'
        break
    except (OSError,AssertionError):
        time.sleep(1)
else:
    raise SystemExit('Local PBX control did not become ready')
PY
ss -H -ltn '( sport = :15061 )' | tee "$logdir/control-listener.txt" | awk '$4 != "127.0.0.1:15061" {bad=1} {n++} END {exit (bad || !n)}'
# Real target service/SDK, no fake backend. Test explicitly opts into local PBX.
export SIP_TEST_STARTED_AT=$(date +%s)
./gradlew --no-daemon :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.darkline.phone.sip.SipLoopbackTest \
  -Pandroid.testInstrumentationRunnerArguments.sipLoopback=true
# A skipped/undiscovered test can otherwise produce a green Gradle task. Require an actual test pass.
python3 - <<'PY'
import os
from pathlib import Path
from xml.etree import ElementTree as ET
case_class = 'com.darkline.phone.sip.SipLoopbackTest'
case_method = 'digestRegistrationOutgoingAndIncomingCallsWithRemoteTone'
matched = []
for file in Path('app/build/outputs/androidTest-results').rglob('*.xml'):
    if file.stat().st_mtime < int(os.environ['SIP_TEST_STARTED_AT']):
        continue
    try:
        tree = ET.parse(file)
    except ET.ParseError:
        continue
    for case in tree.iter('testcase'):
        if case.attrib.get('classname') == case_class and case.attrib.get('name') == case_method:
            matched.append((file, case))
if not matched:
    raise SystemExit('No SIP loopback instrumentation testcase found; a successful build is not acceptance.')
for file, case in matched:
    if any(case.find(tag) is not None for tag in ('skipped', 'error', 'failure')):
        raise SystemExit(f'SIP loopback testcase was skipped or failed: {file}')
print('Actual passing SIP loopback instrumentation result found.')
PY
