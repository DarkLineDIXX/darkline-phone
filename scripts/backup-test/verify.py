#!/usr/bin/env python3
"""Reject ignored, assumed-away, failed or missing opt-in instrumentation stages."""
import re
import sys
from pathlib import Path

log, expected_class, expected_method = sys.argv[1:]
text = Path(log).read_text(encoding="utf-8", errors="replace").replace("\r", "")
codes = re.findall(r"^INSTRUMENTATION_STATUS_CODE:\s*(-?\d+)\s*$", text, re.MULTILINE)
tests = re.findall(r"^INSTRUMENTATION_STATUS:\s*test=(\S+)\s*$", text, re.MULTILINE)
classes = re.findall(r"^INSTRUMENTATION_STATUS:\s*class=(\S+)\s*$", text, re.MULTILINE)
valid = (
    codes.count("1") == 1 and codes.count("0") == 1
    and all(code in {"1", "0"} for code in codes)
    and tests and all(test == expected_method for test in tests)
    and classes and all(name == expected_class for name in classes)
    and re.search(r"\bOK \(1 test\)", text)
    and re.search(r"^INSTRUMENTATION_CODE:\s*-1\s*$", text, re.MULTILINE)
    and not re.search(r"FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED", text)
)
if not valid:
    raise SystemExit(f"Missing, skipped or failing backup restart stage: {expected_class}#{expected_method}")
print(f"Verified executed and passed: {expected_class}#{expected_method}")
