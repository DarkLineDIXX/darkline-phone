#!/usr/bin/env python3
"""Fail closed for absent, skipped, failed or non-visible synthetic UI reports."""
import re
import os
import struct
import sys
from pathlib import Path

folder, variant, *test = sys.argv[1:]
folder = Path(folder)


def read_evidence(path):
    return (path / "evidence.txt").read_text(encoding="utf-8")


if variant == "compare":
    values = {}
    for mode in ("day", "night", "amoled", "compact"):
        evidence = read_evidence(folder / mode)
        match = re.search(r"^keypad=\d+x\d+; luminance=(\d+)$", evidence, re.M)
        if not match:
            raise SystemExit(f"Missing rendered keypad evidence: {mode}")
        values[mode] = int(match.group(1))
    if values["day"] - values["night"] < 40:
        raise SystemExit(f"Day/night rendered palettes did not differ enough: {values}")
    if values["day"] < 150 or values["compact"] < 150 or values["night"] > 100 or values["amoled"] > 100:
        raise SystemExit(f"Rendered keypad does not match explicit light/dark appearance: {values}")
    print(f"Verified actual day/night palette contrast and compact viewport: {values}")
    sys.exit(0)

expected_class, expected_method = test
text = (folder / "instrumentation.txt").read_text(encoding="utf-8", errors="replace").replace("\r", "")
codes = re.findall(r"^INSTRUMENTATION_STATUS_CODE:\s*(-?\d+)\s*$", text, re.M)
tests = re.findall(r"^INSTRUMENTATION_STATUS:\s*test=(\S+)\s*$", text, re.M)
classes = re.findall(r"^INSTRUMENTATION_STATUS:\s*class=(\S+)\s*$", text, re.M)
valid = (codes.count("1") == 1 and codes.count("0") == 1 and all(c in {"1", "0"} for c in codes)
         and tests and all(t == expected_method for t in tests)
         and classes and all(c == expected_class for c in classes)
         and re.search(r"\bOK \(1 test\)", text)
         and re.search(r"^INSTRUMENTATION_CODE:\s*-1\s*$", text, re.M)
         and not re.search(r"FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED", text))
if not valid:
    raise SystemExit(f"Missing, skipped or failing production UI test: {variant}")
evidence = read_evidence(folder)
if variant == "legal-font":
    observed = re.search(r"^font_scale=(\d+(?:\.\d+)?)$", evidence, re.M)
    if not observed or float(observed.group(1)) < 1.25 or not all(re.search(rf"^{key}=true$", evidence, re.M) for key in ("legal_controls_reachable", "legal_large_font_ack")):
        raise SystemExit("Missing actual enlarged font legal acceptance")
    print(f"Verified legal modal at actual font scale {observed.group(1)}")
    sys.exit(0)
checks = ["recents_to_keypad=true", "action_dial_and_suggestion_fill=true", "erase_and_clear=true",
          "contacts_search_accessibility=true", "no_call_session_or_log=true", "keypad_digit=true",
          "call_action_visible_enabled=true", "keypad_last_row_visible=true",
          "empty_call_action_disabled=true", "archive_messages_navigation_labeled=true", "archive_messages_navigation_route=true", "backup_settings_only_route=true", "legal_later_no_ack=true", "legal_back_no_ack=true", "legal_warm_dial_intent_without_ack=true", "legal_dial_intent_without_ack=true", "legal_ack_persisted=true", "legal_settings_route=true", "legal_fixed_https_links=true", "all_navigation_tabs_labeled=true", "contacts_selected_add_actionable=true", "contact_settings_route=true", "keypad_selected_recents_actionable=true", "native_tab_pointer_route=true", "native_tab_keyboard_route=true", "keypad_system_back=true", "settings_visible_back=true", "contact_index_jump=true"]
if variant == "compact":
    checks += ["compact_keypad_visible=true"]
if variant == "day":
    checks += ["t9_name_to_dial_target=true"]
if not all(re.search(rf"^{re.escape(c)}$", evidence, re.M) for c in checks):
    raise SystemExit(f"Missing asserted UI state: {variant}")
viewport = re.search(r"^viewport_dp=(\d+)x(\d+); system_night=(true|false); app_theme=(light|dark|amoled)$", evidence, re.M)
if not viewport or viewport.group(4) != ("dark" if variant == "night" else "amoled" if variant == "amoled" else "light"):
    raise SystemExit(f"Incorrect viewport/product appearance state: {variant}")
if variant == "compact" and not 300 <= int(viewport.group(1)) <= 400:
    raise SystemExit("Compact viewport was not applied")
if os.getenv("DARKLINE_TALL_PREVIEW") == "1" and variant != "compact" and (int(viewport.group(1)) < 360 or int(viewport.group(2)) < 750):
    raise SystemExit("Tall phone-like viewport was not applied")

screens = ["recents", "keypad", "contacts", "search", "settings", "contact-settings", "legal"] + (["t9"] if variant == "day" else [])
for screen in screens:
    data = (folder / f"{screen}.png").read_bytes()
    if len(data) < 512 or data[:8] != b"\x89PNG\r\n\x1a\n" or data[12:16] != b"IHDR":
        raise SystemExit(f"Missing real PNG screenshot: {variant}/{screen}")
    width, height = struct.unpack(">II", data[16:24])
    match = re.search(rf"^{screen}=(\d+)x(\d+); luminance=(\d+)$", evidence, re.M)
    if not match or tuple(map(int, match.groups()[:2])) != (width, height) or min(width, height) < 100:
        raise SystemExit(f"Screenshot dimensions mismatch: {variant}/{screen}")
    if screen == "keypad":
        luminance = int(match.group(3))
        if (variant in {"night", "amoled"} and luminance > 100) or (variant not in {"night", "amoled"} and luminance < 150):
            raise SystemExit(f"Actual keypad palette inconsistent with product theme: {variant}, luminance={luminance}")
    print(f"Verified {variant}/{screen}: {width}x{height}")
