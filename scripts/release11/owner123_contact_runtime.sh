#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
set -euo pipefail
[[ "$GITHUB_ACTIONS" == true && "$GITHUB_REPOSITORY" == DarkLineDIXX/darkline-phone && "$GITHUB_REF" == refs/heads/verify/1.2.3-contact-hotfix ]]
[[ "$(git rev-parse HEAD)" == "$GITHUB_SHA" ]]
serial="$(adb devices | awk '$2=="device"{print $1}')"
[[ "$serial" =~ ^emulator-[0-9]+$ ]]
ADB=(adb -s "$serial")
[[ "$("${ADB[@]}" shell getprop ro.build.version.sdk | tr -d '\r')" == 36 ]]
"${ADB[@]}" install -g app/build/outputs/apk/debug/app-debug.apk
"${ADB[@]}" install -g app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
"${ADB[@]}" shell pm grant com.darkline.phone android.permission.READ_CONTACTS
"${ADB[@]}" shell pm grant com.darkline.phone android.permission.WRITE_CONTACTS
"${ADB[@]}" shell am instrument -w -r -e class com.darkline.phone.contactdetail.ContactProviderAndroidTest,com.darkline.phone.contactdetail.ContactEditorAndroidTest,com.darkline.phone.contactdetail.PrismSecondNumberAndroidTest com.darkline.phone.test/androidx.test.runner.AndroidJUnitRunner > "$RUNNER_TEMP/contact123-instrumentation.txt" 2>&1
cat "$RUNNER_TEMP/contact123-instrumentation.txt"
python3 -B - "$RUNNER_TEMP" <<'PY'
import json,os,re,sys
from pathlib import Path
p=Path(sys.argv[1]); text=(p/'contact123-instrumentation.txt').read_text()
assert re.search(r'^OK \(11 tests\)\s*$',text,re.M), 'Expected all 11 actual contact tests to pass'
assert not re.search(r'FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED|shortMsg=',text)
(p/'contact123-runtime.json').write_text(json.dumps({'source_commit':os.environ['GITHUB_SHA'],'api':36,'tests':11,'passed':True},indent=2))
PY
