#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""1.2.1 changed-feature engineering verification, never a release or carrier test.

Runs only on the reviewed disposable GitHub emulator branch. App APKs remain
on the runner. One real framework inbound path is exercised with the emulator
GSM modem; all quick reply tests use synthetic callbacks, never SMS delivery.
"""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import time
import xml.etree.ElementTree as ET

from patch112_targeted import PKG, RUNNER, command, need, sha, row, parse_one, TargetedAttempts, png_dimensions
from patch120_targeted import candidate_failure_summary
from lean_apk import payload

REPO = "DarkLineDIXX/darkline-phone"
BRANCH = "refs/heads/verify/1.2.1-candidate"
BASE = "ac04898b9f6cb6f0e751e66c89d205e66cf93c1c"
APK = Path("app/build/outputs/apk/debug/app-debug.apk")
TEST = Path("app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk")
OUT = Path("verification-121")
JVM_CLASSES = (
    "com.darkline.phone.telecom.CallRuntimePolicyTest",
    "com.darkline.phone.telecom.CallProximityAndReplyPolicyTest",
    "com.darkline.phone.telecom.ProximityTouchGateTest",
    "com.darkline.phone.quickreply.QuickReplyPolicyTest",
    "com.darkline.phone.businesscard.BusinessCardTest",
    "com.darkline.phone.contactdetail.ContactDraftPolicyTest",
    "com.darkline.phone.ui.PrismJournalTest",
    "com.darkline.phone.media.NoiseScenePolicyTest",
    "com.darkline.phone.media.MediaPhotoPolicyTest",
    "com.darkline.phone.media.ArchiveGroupingPolicyTest",
)

# Named new policy cases cannot be silently replaced by a single passing test.
JVM_REQUIRED = {
    "com.darkline.phone.telecom.CallProximityAndReplyPolicyTest": {
        "proximityRequiresRealOffHookEarpieceAudioAndReleasesForEveryOtherState",
        "invalidSensorSamplesDoNotInventFarOrNear",
        "quickReplyRequiresExactRingingCapabilityAndPermittedTelephoneNumber",
        "quickReplyGateRejectsUnauthorizedStalePendingDuplicateAndInvalidText",
    },
    "com.darkline.phone.quickreply.QuickReplyPolicyTest": {
        "validPublicLinksAndStrictRejection", "explicitCardLinkWinsAndAmbiguityIsOmitted",
        "templatesAreBoundedAndExact", "lockedOnlyGenericEnabledDefaults",
        "cardSharesTelegramOnlyBySelection", "socialProfilesNormalizeWithoutOpeningOrGuessing",
        "multiChannelPlainTextAndMissingLinks",
    },
    "com.darkline.phone.ui.PrismJournalTest": {
        "blockedAndMissedNeverMerge", "onlyBlockedNumbersCanBeHidden", "slotLabelDoesNotDuplicateSim",
    },
    "com.darkline.phone.telecom.ProximityTouchGateTest": {
        "nearMidGestureCancelsAndFarNeedsNewDown", "initialNearAndMultitouchConsumed", "freshGestureAfterFarAllowed",
    },
    "com.darkline.phone.media.NoiseScenePolicyTest": {
        "deterministicScenesDifferAndZeroNoisePreservesVoice", "sceneComparisonsAreFinite",
    },
    "com.darkline.phone.media.MediaPhotoPolicyTest": {"photoDimensionsAreBounded"},
    "com.darkline.phone.media.ArchiveGroupingPolicyTest": {"groupsRetainDateOrderAndFilter"},
}
TELECOM = "com.darkline.phone.telecom."
NOTICES = TELECOM + "CallRuntimeNotificationAndroidTest"
PROXIMITY = TELECOM + "CallProximityControllerAndroidTest"
PRISM = TELECOM + "PrismCallUiAndroidTest"
QUICK = "com.darkline.phone.quickreply.QuickReplyAndroidTest"
CONTACT = "com.darkline.phone.contactdetail.ContactProviderAndroidTest"
SCREENING = "com.darkline.phone.screening.ScreeningAndroidTest"
NOTICE_PRIVACY = TELECOM + "CallNoticePrivacyAndroidTest"
CARD = "com.darkline.phone.businesscard.BusinessCardScreenTest"
SETTINGS = "com.darkline.phone.ui.SettingsCenterAndroidTest"
GSM = TELECOM + "CallRuntimeRealEmulatorTest"
GSM_METHOD = "emulatorIncomingBindsAndRemoteCancelClearsNotification"
GSM_NUMBER = "2025550100"
MARKER = "cache/verify121-gsm-ringing.txt"
MARKER_BYTES = b"ringing-and-notification-present\n"
VISUAL_NAMES = (
    "incoming-393.png", "incoming-320-enlarged.png",
    "active-393.png", "locked-amoled-393.png",
)
VISUAL_METHOD = "syntheticRendererVisualEvidence"

# Minimum independently reviewed changed-feature methods on both ends of the
# API range. Extra current-platform route/dynamic palette/render coverage is
# separate; actual Telecom ingress is last so its synthetic call-log entry
# cannot contaminate the UI/fixture tests.
COMMON = (
    (NOTICES, "incomingIntentIsBoundToPrivateUiAndNoIdentityLeaks"),
    (NOTICES, "activeCannotRequestFullScreenAndActionsAreScoped"),
    (NOTICES, "blockedChannelIsNotReportedAsInterrupting"),
    (NOTICES, "dndSuppressedIncomingNeverRequestsFullScreen"),
    (NOTICES, "normalIncomingRetainsCallStyleAndFullScreen"),
    (NOTICE_PRIVACY, "realNotificationNeverCarriesSyntheticCallerIdentifiers"),
    (SCREENING, "realTelecomResponseKeepsBlockedCallLogAndDistinguishesSilence"),
    (PROXIMITY, "unavailableSensorDoesNotCreatePersistentProtection"),
    (PROXIMITY, "controllerReleasesAndCancelsPendingFarCallback"),
    (PRISM, "incomingActionsStayVisibleOnSmallDisplay"),
    (PRISM, "privateLockHasNoCallerMetadata"),
    (PRISM, "activeShowsOnlyCapabilitiesAndCanEnd"),
    (PRISM, "quickReplyShowsExactTextAndOnlySendsOnConfirmedTap"),
    (PRISM, "quickReplyUnavailableWhenUnsupported"),
    (PRISM, "quickReplyInvalidatesWhenCallChangesOrLocks"),
    (PRISM, "protectedCallControlsRejectTouches"),
    (PRISM, "audioChooserUsesActualPort"),
    (QUICK, "localEncryptedStoreAndCardSubstitution"),
    (QUICK, "settingsEditorOpensAndSaves"),
    (QUICK, "personalCardSelectionPersistsWithoutUnselectedFields"),
    (CONTACT, "createsEditsSelectedRawAndPreservesUnknownRows"),
    (CONTACT, "staleVersionRejectsWithoutPartialWrite"),
    (CONTACT, "aggregateSourcesRemainSeparateAndSystemStarExplicit"),
    ("com.darkline.phone.ui.PrismDialpadGeometryTest", "t9NeverMovesVisibleDigits"),
    ("com.darkline.phone.debug.DebugLabAndroidTest", "exactCodeOpensLabAndNeverCalls"),
    ("com.darkline.phone.debug.DebugLabBackgroundAndroidTest", "backgroundTimeoutProducesSilentTestNotificationAndOneTimeSyntheticOpen"),
    ("com.darkline.phone.debug.DebugLabBackgroundAndroidTest", "cancelledBackgroundTimerNeverPostsNotification"),
    ("com.darkline.phone.debug.DebugLabAndroidTest", "countdownCanCancelAndSyntheticCallActionsStayLocal"),
    ("com.darkline.phone.debug.DebugLabAndroidTest", "syntheticQuickReplyAndProtectionAreLocal"),
)
LATEST = (
    ("com.darkline.phone.media.VideoBackdropAndroidTest", "syntheticDocumentValidationAndPlaybackPreview"),
    ("com.darkline.phone.media.VideoBackdropAndroidTest", "missingDocumentShowsSafeFallback"),
    ("com.darkline.phone.media.VoiceReferenceAndroidTest", "exactPublicDomainVoiceResourceDecodesAndMeasuresRepeatably"),
    (CARD, "previewContainsSelectedFieldsOnly"),
    (SETTINGS, "searchCapabilityAndOpenUpdaterWithoutNetwork"),
    (PRISM, "selectingToneDoesNotExposeDigits"),
    (PRISM, "dynamicPaletteAndAmoledAreIndependent"),
    (PRISM, VISUAL_METHOD),
)
MATRIX = {
    "29": COMMON + ((GSM, GSM_METHOD),),
    "37.2": COMMON + LATEST + ((GSM, GSM_METHOD),),
}

def checked_source(source):
    need(os.environ.get("GITHUB_ACTIONS") == "true"
         and os.environ.get("GITHUB_REPOSITORY") == REPO
         and os.environ.get("GITHUB_REF") == BRANCH
         and os.environ.get("GITHUB_EVENT_NAME") == "push",
         "reviewed candidate CI only")
    need(re.fullmatch(r"[0-9a-f]{40}", source)
         and os.environ.get("GITHUB_SHA") == source
         and command("git", "rev-parse", "HEAD").stdout.decode().strip() == source,
         "exact source commit")
    need(command("git", "merge-base", "--is-ancestor", BASE, source, ok=False).returncode == 0,
         "reviewed 1.2.0 base must be ancestor")
    for api, tests in MATRIX.items():
        need(len(tests) == len(set(tests)) and tests[-1] == (GSM, GSM_METHOD),
             "unique exact ordered instrumentation matrix")
        for cls, method in tests:
            need(re.fullmatch(r"com\.darkline\.phone(?:\.[A-Za-z_][A-Za-z0-9_]*){2,8}", cls)
                 and re.fullmatch(r"[A-Za-z_][A-Za-z0-9_]{1,127}", method),
                 "fixed app test identity")

def write_new(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("x", encoding="utf-8") as f:
        json.dump(data, f, sort_keys=True, indent=2)
        f.write("\n")

def static(source, tools, out):
    checked_source(source)
    actual, _, native = payload(APK)
    test = row(TEST)
    command(str(tools / "apksigner"), "verify", "--verbose", str(APK))
    text = command(str(tools / "aapt2"), "dump", "badging", str(APK)).stdout.decode()
    lines = text.splitlines()
    pkg = [line for line in lines if line.startswith("package:")]
    need(len(pkg) == 1, "one binary manifest package")
    fields = dict(re.findall(r"([A-Za-z][A-Za-z0-9]*)='([^']*)'", pkg[0]))
    need(fields.get("name") == PKG and fields.get("versionName") == "1.2.1"
         and fields.get("versionCode") == "6" and not fields.get("split"),
         "actual binary 1.2.1 code6 package")
    need("sdkVersion:'29'" in lines or "minSdkVersion:'29'" in lines,
         "actual minSdk29")
    need("targetSdkVersion:'37'" in lines, "actual targetSdk37")
    permissions = {m[1] for line in lines
                   if (m := re.match(r"^\s*uses-permission(?:-sdk-\d+)?:\s+name=['\"]([^'\"]+)['\"]", line))}
    needed = {"WAKE_LOCK", "CALL_PHONE", "READ_PHONE_STATE", "READ_CALL_LOG", "READ_CONTACTS",
              "POST_NOTIFICATIONS", "USE_FULL_SCREEN_INTENT", "VIBRATE", "NFC", "RECORD_AUDIO",
              "WRITE_CONTACTS", "WRITE_CALL_LOG", "CAMERA", "INTERNET", "ACCESS_NETWORK_STATE",
              "MODIFY_AUDIO_SETTINGS", "REQUEST_INSTALL_PACKAGES", "RECEIVE_BOOT_COMPLETED"}
    forbidden = {"SEND_SMS", "READ_SMS", "WRITE_SMS", "RECEIVE_SMS", "RECEIVE_MMS", "RECEIVE_WAP_PUSH",
                 "ACCESS_NOTIFICATION_POLICY", "SYSTEM_ALERT_WINDOW", "CAPTURE_AUDIO_OUTPUT",
                 "FOREGROUND_SERVICE_MICROPHONE", "QUERY_ALL_PACKAGES"}
    need({"android.permission." + x for x in needed} <= permissions
         and not ({"android.permission." + x for x in forbidden} & permissions),
         "actual binary proximity permission and no broad SMS or DND privileges")
    optional = {m[1] for line in lines if (m := re.match(r"^\s*uses-feature-not-required:\s+name=['\"]([^'\"]+)['\"]", line))}
    required = {m[1] for line in lines if (m := re.match(r"^\s*uses-feature:\s+name=['\"]([^'\"]+)['\"]", line))}
    feature = "android.hardware.sensor.proximity"
    need(feature in optional and feature not in required, "optional proximity sensor")
    jvm = {}
    for cls in JVM_CLASSES:
        path = Path("app/build/test-results/testDebugUnitTest") / ("TEST-" + cls + ".xml")
        root = ET.fromstring(path.read_bytes())
        need(root.tag == "testsuite" and root.get("name") == cls,
             "exact scoped JVM class " + cls)
        n = int(root.get("tests", "0"))
        need(n > 0 and all(root.get(k) == "0" for k in ("failures", "errors", "skipped")),
             "JVM tests not fully passed " + cls)
        need(len(root.findall("testcase")) == n
             and all(t.get("classname") == cls and not list(t.findall("skipped")) for t in root.findall("testcase")),
             "actual JVM methods for " + cls)
        names = {t.get("name") for t in root.findall("testcase")}
        need(JVM_REQUIRED.get(cls, set()) <= names, "required new policy methods for " + cls)
        jvm[cls] = n
    write_new(out, {
        "schema": "darkline-121-engineering-static-v1", "source_commit": source,
        "debug_apk": actual, "test_apk": test, "native_libraries": sorted(native),
        "actual_version": "1.2.1", "actual_version_code": 6,
        "jvm_tests_per_class": jvm, "actual_debug_signature_verified": True,
        "owner_signature_used": False, "release_apk_uploaded": False,
        "physical_device_verified": False, "public_release_approved": False,
        "apk_broad_sms_permissions_absent": True, "optional_proximity_sensor": True,
    })
    print("Scoped JVM classes/methods passed:", len(jvm), sum(jvm.values()), flush=True)

def run(api, source, out):
    checked_source(source)
    need(api in MATRIX and not out.exists(), "exact fresh runtime report")
    devs = [l.split()[0] for l in command("adb", "devices").stdout.decode().splitlines()
            if len(l.split()) == 2 and l.split()[1] == "device"]
    need(len(devs) == 1 and re.fullmatch(r"emulator-\d+", devs[0]), "one disposable AVD")
    serial = devs[0]
    def adb(*a, timeout=180, ok=True):
        return command("adb", "-s", serial, *a, timeout=timeout, ok=ok)
    def shell(*a, timeout=180, ok=True):
        return adb("shell", *a, timeout=timeout, ok=ok)
    def prop(n):
        return shell("getprop", n).stdout.decode().strip()
    def disposable():
        return (prop("ro.kernel.qemu") == "1" or prop("ro.boot.qemu") == "1") \
            and prop("ro.hardware") in ("ranchu", "goldfish") and prop("ro.product.cpu.abi") == "x86_64"
    need(disposable(), "disposable x86_64 emulator; never physical device")
    major, full, minor = prop("ro.build.version.sdk"), prop("ro.build.version.sdk_full"), prop("ro.build.version.sdk_minor")
    need(api == "29" and major == "29" or api == "37.2" and major == "37"
         and (full == "37.2" or not full and minor == "2"), "exact API")
    ar, tr = row(APK), row(TEST)
    need(not shell("pm", "path", PKG, ok=False).stdout.strip(), "fresh emulator app not installed")
    for args in ((str(APK),), ("-t", str(TEST))):
        need(b"Success" in adb("install", *args, timeout=240).stdout.splitlines(), "actual fixture installed")
    need("instrumentation:" + RUNNER + " (target=" + PKG + ")" in
         shell("pm", "list", "instrumentation").stdout.decode().splitlines(), "exact runner")
    role_help = shell("cmd", "role", "help", ok=False).stdout.decode("utf-8", "replace")
    def held(role):
        if "get-role-holders" in role_help:
            r = shell("cmd", "role", "get-role-holders", "--user", "0", role, ok=False)
            return r.returncode == 0 and PKG in {v.strip() for v in re.split(r"[;\r\n]", r.stdout.decode("utf-8", "replace"))}
        r = shell("dumpsys", "role", ok=False)
        if r.returncode != 0:
            return False
        user = right = found = own = False
        for line in r.stdout.decode("utf-8", "replace").splitlines():
            line = line.strip()
            if re.match(r"^user_id\s*[:=]", line):
                user = re.sub(r"^user_id\s*[:=]\s*", "", line) == "0"
                right = False
            elif re.match(r"^name\s*[:=]", line):
                right = user and re.sub(r"^name\s*[:=]\s*", "", line) == role
                found |= right
            elif re.match(r"^holders\s*[:=]", line) and right:
                own |= re.sub(r"^holders\s*[:=]\s*", "", line) == PKG
        return found and own
    roles = ("android.app.role.DIALER", "android.app.role.CALL_SCREENING")
    for role in roles:
        for _ in range(3):
            if held(role):
                break
            try:
                shell("cmd", "role", "add-role-holder", "--user", "0", role, PKG, timeout=18, ok=False)
            except subprocess.TimeoutExpired:
                pass
            for _ in range(8):
                if held(role):
                    break
                time.sleep(1)
        need(held(role), "actual disposable role assignment " + role)
    for permission in ("READ_CONTACTS", "WRITE_CONTACTS", "READ_CALL_LOG", "READ_PHONE_STATE"):
        shell("pm", "grant", PKG, "android.permission." + permission)
    if api != "29":
        shell("pm", "grant", PKG, "android.permission.POST_NOTIFICATIONS")

    def reentry():
        shell("am", "force-stop", PKG)
        return disposable() and shell("pm", "path", PKG).stdout.strip().startswith(b"package:") and all(held(role) for role in roles)

    def inspect_test_output(r, cls, method):
        try:
            need(r.returncode == 0, "instrumentation shell failed")
            return parse_one(r.stdout, cls, method)
        except ValueError:
            print("SANITIZED_TARGET_FAILURE", cls + "#" + method,
                  json.dumps(candidate_failure_summary(r.stdout), sort_keys=True), flush=True)
            raise

    def instrument(cls, method):
        shell("am", "force-stop", PKG)
        extra = []
        if method == VISUAL_METHOD:
            need(api == "37.2" and cls == PRISM, "only exact synthetic visual fixture")
            shell("run-as", PKG, "rm", "-rf", "cache/prism-ux-evidence", ok=False)
            extra = ["-e", "darkline_prism_visual", "1"]
        r = shell("am", "instrument", "-w", "-r", "-e", "class", cls + "#" + method, *extra, RUNNER, timeout=240, ok=False)
        result = inspect_test_output(r, cls, method)
        if method == VISUAL_METHOD:
            directory = out.parent / "synthetic-prism"
            directory.mkdir(exist_ok=False)
            images = {}
            for name in VISUAL_NAMES:
                r = adb("exec-out", "run-as", PKG, "cat", "cache/prism-ux-evidence/" + name, ok=False)
                need(r.returncode == 0 and 24 < len(r.stdout) <= 10_000_000, "actual synthetic renderer PNG")
                w, h = png_dimensions(r.stdout)
                path = directory / name
                with path.open("xb") as f:
                    f.write(r.stdout)
                images[name] = {**row(path), "width": w, "height": h}
            result["synthetic_prism_pngs"] = images
            shell("run-as", PKG, "rm", "-rf", "cache/prism-ux-evidence")
        return result

    def emu(*args):
        need(disposable(), "safe fixture for emulator modem command")
        r = adb("emu", *args, timeout=15, ok=False)
        need(r.returncode == 0 and b"OK" in r.stdout.splitlines()
             and not any(line.startswith(b"KO") for line in r.stdout.splitlines()),
             "Android emulator modem console command failed")
        return r.stdout

    def locked_keyguard():
        # Only boolean evidence derived from framework state is retained.
        output = shell("dumpsys", "window", "policy", timeout=10, ok=False).stdout.decode("utf-8", "replace")
        return bool(re.search(r"(?m)^\s*m(?:KeyguardShowing|ShowingLockscreen)\s*[=:]\s*true\b", output)
                    or re.search(r"(?ms)KeyguardServiceDelegate[^\n]*\n.{0,1600}?^\s*showing=true\b", output))

    def lock_fixture():
        shell("input", "keyevent", "KEYCODE_SLEEP")
        # Wait for verified keyguard rather than guessing from display power.
        until = time.monotonic() + 12
        while time.monotonic() < until:
            if locked_keyguard():
                return True
            time.sleep(.5)
        return False

    def unlock_fixture():
        shell("input", "keyevent", "KEYCODE_WAKEUP")
        shell("wm", "dismiss-keyguard", ok=False)
        shell("input", "keyevent", "KEYCODE_HOME")

    def current_incall_resumed():
        output = shell("dumpsys", "activity", "activities", timeout=10, ok=False).stdout.decode("utf-8", "replace")
        return any(re.search(r"\b(?:topResumedActivity|mResumedActivity)\b", line)
                   and re.search(r"\bcom\.darkline\.phone/(?:com\.darkline\.phone)?\.telecom\.InCallActivity\b", line)
                   for line in output.splitlines())

    def locked_fixture_availability():
        need(disposable(), "keyguard fixture must be disposable")
        # No credential is created or manipulated. This sets only an insecure
        # test keyguard and the app's known full-screen permission on the AVD.
        r = shell("locksettings", "set-disabled", "false", ok=False)
        if r.returncode != 0:
            return "insecure_keyguard_setting_unavailable"
        appop = "android:use_full_screen_intent"
        r = shell("cmd", "appops", "set", PKG, appop, "allow", ok=False)
        if r.returncode != 0:
            return "full_screen_test_appop_unavailable"
        status = shell("cmd", "appops", "get", PKG, appop, ok=False).stdout.decode("utf-8", "replace")
        if not re.search(r"(?im)^\s*(?:android:use_full_screen_intent|USE_FULL_SCREEN_INTENT):\s*allow\b", status):
            return "full_screen_test_appop_unconfirmed"
        try:
            unlock_fixture()
            if not lock_fixture():
                return "keyguard_showing_state_unconfirmed"
        finally:
            unlock_fixture()
        return None

    def real_emulator_call(locked=False):
        # Run last; no private contacts, real carrier, SMS or audio performed.
        need(disposable() and all(held(role) for role in roles), "synthetic modem fixture only")
        need(GSM_NUMBER.encode() not in emu("gsm", "list"), "no pre-existing synthetic modem call")
        shell("am", "force-stop", PKG)
        # Test ONLY DND off. Never change actual user's settings or impersonate favored contact.
        if shell("settings", "get", "global", "zen_mode").stdout.strip() != b"0":
            shell("cmd", "notification", "set_dnd", "all")
        need(shell("settings", "get", "global", "zen_mode").stdout.strip() == b"0",
             "DND off in disposable emulator")
        unlock_fixture()
        shell("run-as", PKG, "rm", "-f", MARKER)
        process = None
        modem_started = False
        marker_seen = False
        cancelled = False
        result = None
        top_resumed = False
        with tempfile.TemporaryFile() as raw:
            try:
                process = subprocess.Popen(
                    ["adb", "-s", serial, "shell", "am", "instrument", "-w", "-r", "-e", "class",
                     GSM + "#" + GSM_METHOD, RUNNER], stdout=raw, stderr=subprocess.STDOUT)
                time.sleep(5)
                need(process.poll() is None, "instrumentation still awaiting modem ingress")
                if locked:
                    need(lock_fixture(), "actual keyguard showing before synthetic incoming")
                modem_started = True
                emu("gsm", "call", GSM_NUMBER)
                deadline = time.monotonic() + 30
                while time.monotonic() < deadline and process.poll() is None:
                    try:
                        r = adb("exec-out", "run-as", PKG, "cat", MARKER, timeout=5, ok=False)
                    except subprocess.TimeoutExpired:
                        continue
                    if r.returncode == 0 and r.stdout == MARKER_BYTES:
                        marker_seen = True
                        break
                    time.sleep(.5)
                if locked and marker_seen:
                    until = time.monotonic() + 12
                    while time.monotonic() < until and process.poll() is None:
                        if current_incall_resumed():
                            top_resumed = True
                            break
                        time.sleep(.5)
                # Teardown before reading test outcome. No stale call is allowed even if failed.
                emu("gsm", "cancel", GSM_NUMBER)
                cancelled = True
                rc = process.wait(timeout=65)
                raw.seek(0)
                result = inspect_test_output(subprocess.CompletedProcess([], rc, raw.read()), GSM, GSM_METHOD)
                need(marker_seen, "actual owned ringing notification marker before remote cancel")
                need(GSM_NUMBER.encode() not in emu("gsm", "list"), "emulator modem remote cancel complete")
            finally:
                if modem_started and not cancelled:
                    adb("emu", "gsm", "cancel", GSM_NUMBER, timeout=15, ok=False)
                if process is not None and process.poll() is None:
                    process.kill()
                    process.wait(timeout=5)
                shell("run-as", PKG, "rm", "-f", MARKER, ok=False)
                if locked:
                    unlock_fixture()
        need(result is not None and marker_seen and cancelled, "actual emulator framework test complete")
        result.update({"emulator_modem_inbound": True, "ringing_notice_marker_sha256": sha(MARKER_BYTES),
                       "remote_cancel": True, "carrier_call": False, "sms_sent": False})
        if locked:
            need(top_resumed, "actual app InCallActivity reached top resumed on locked synthetic ingress")
            result.update({"keyguard_showing_before_ingress": True, "actual_incall_activity_top_resumed": True,
                           "explicit_activity_launch": False})
        return result

    attempts = TargetedAttempts()
    for cls, method in MATRIX[api]:
        label = cls + "#" + method
        if (cls, method) == (GSM, GSM_METHOD):
            attempts.run(label, real_emulator_call, reentry)
        else:
            attempts.run(label, lambda cls=cls, method=method: instrument(cls, method), reentry)
    attempts.finish(len(MATRIX[api]))
    need([(r["class"], r["method"]) for r in attempts.tests] == list(MATRIX[api]),
         "exact ordered tests")
    locked = {"status": "not_selected_api29"}
    if api == "37.2":
        reason = locked_fixture_availability()
        if reason is None:
            actual = real_emulator_call(locked=True)
            locked = {"status": "passed", "actual_test": actual}
        else:
            locked = {"status": "not_run", "reason": reason}
            print("LOCKED_INCOMING_FIXTURE_UNAVAILABLE", reason, flush=True)
    need(ar == row(APK) and tr == row(TEST), "fixture bytes unchanged")
    proof = {
        "schema": "darkline-121-engineering-runtime-v1", "source_commit": source, "api": api,
        "debug_apk": ar, "test_apk": tr, "actual_test_results": attempts.tests,
        "all_reviewed_runtime_methods_passed": True, "fixture_is_disposable_x86_64": True,
        "emulator_modem_framework_inbound_and_cleanup_passed": True,
        "locked_framework_probe": locked,
        "physical_device_verified": False, "actual_carrier_call_verified": False,
        "actual_call_audio_verified": False, "real_sms_delivery_verified": False,
        "oem_fullscreen_and_proximity_verified": False, "public_release_approved": False,
    }
    write_new(out, proof)
    print("Exact changed-feature methods verified:", api, len(attempts.tests), flush=True)

def bind(source):
    checked_source(source)
    s = json.loads((OUT / "static.json").read_text())
    need(s["source_commit"] == source and s["actual_version"] == "1.2.1" and s["actual_version_code"] == 6,
         "static proof identity")
    counts = {}
    locked_status = None
    for api in MATRIX:
        r = json.loads((OUT / ("runtime-" + api + ".json")).read_text())
        need(r["schema"] == "darkline-121-engineering-runtime-v1" and r["source_commit"] == source
             and r["api"] == api and r["all_reviewed_runtime_methods_passed"] is True
             and r["debug_apk"] == s["debug_apk"] and r["test_apk"] == s["test_apk"],
             "exact runtime/static byte binding")
        methods = r["actual_test_results"]
        need([(t["class"], t["method"]) for t in methods] == list(MATRIX[api])
             and all(t["actual_passed"] is True and re.fullmatch(r"[a-f0-9]{64}", t["instrumentation_sha256"]) for t in methods),
             "exact mandatory passed runtime tests")
        need(methods[-1]["emulator_modem_inbound"] is True and methods[-1]["remote_cancel"] is True
             and methods[-1]["sms_sent"] is False, "actual modem path and no SMS")
        locked = r["locked_framework_probe"]
        if api == "37.2":
            locked_status = locked["status"]
            need(locked_status in {"passed", "not_run"}, "explicit optional locked framework probe status")
            if locked_status == "passed":
                t = locked["actual_test"]
                need(t["class"] == GSM and t["method"] == GSM_METHOD and t["actual_passed"] is True
                     and t["emulator_modem_inbound"] is True and t["remote_cancel"] is True
                     and t["keyguard_showing_before_ingress"] is True and t["actual_incall_activity_top_resumed"] is True
                     and t["explicit_activity_launch"] is False and t["sms_sent"] is False
                     and re.fullmatch(r"[a-f0-9]{64}", t["instrumentation_sha256"]), "actual locked framework result")
            else:
                need(locked["reason"] in {"insecure_keyguard_setting_unavailable", "full_screen_test_appop_unavailable",
                    "full_screen_test_appop_unconfirmed", "keyguard_showing_state_unconfirmed"}, "explicit fixture limitation")
            vis = next(t["synthetic_prism_pngs"] for t in methods if t["method"] == VISUAL_METHOD)
            need(set(vis) == set(VISUAL_NAMES), "exact synthetic visual evidence")
            for name, r in vis.items():
                path = OUT / "synthetic-prism" / name
                need(all(r[k] == v for k, v in row(path).items()), "exact visual hash")
                need((r["width"], r["height"]) == png_dimensions(path.read_bytes()), "exact visual dimensions")
        else:
            need(locked == {"status":"not_selected_api29"}, "exact optional locked probe API scope")
        counts[api] = len(methods)
    need(s["debug_apk"] == row(APK) and s["test_apk"] == row(TEST), "exact final fixture bytes")
    write_new(OUT / "summary.json", {
        "schema": "darkline-121-engineering-summary-v1", "source_commit": source,
        "actual_jvm_method_count": sum(s["jvm_tests_per_class"].values()), "actual_runtime_method_counts": counts,
        "emulator_gsm_ingress_and_cancel_verified": True, "all_scoped_checks_passed": True,
        "latest_emulator_locked_framework_status": locked_status, "physical_oem_lock_screen_verified": False,
        "debug_fixture_only": True, "owner_signature_used": False, "release_apk_uploaded": False,
        "physical_device_verified": False, "play_protect_cleared": False, "public_release_approved": False,
    })
    print("1.2.1 exact engineering gates passed, not a release:", counts, flush=True)

if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("action", choices=("static", "runtime", "bind"))
    p.add_argument("--source", required=True)
    p.add_argument("--api", choices=tuple(MATRIX))
    p.add_argument("--tools", type=Path)
    a = p.parse_args()
    if a.action == "static":
        need(a.tools is not None, "verified build tools")
        static(a.source, a.tools, OUT / "static.json")
    elif a.action == "runtime":
        need(a.api is not None, "exact API")
        run(a.api, a.source, OUT / ("runtime-" + a.api + ".json"))
    else:
        bind(a.source)
