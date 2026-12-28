#!/usr/bin/env python3
import importlib.util
import pathlib
import tempfile
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("signed_tools", pathlib.Path(__file__).with_name("verify-signed-apk-toolchain.py"))
m = importlib.util.module_from_spec(spec)
spec.loader.exec_module(m)
CERT = "a" * 64
BADGING = "package: name='com.darkline.phone' versionCode='1' versionName='1.0.0' compileSdkVersion='37'\nminSdkVersion:'29'\ntargetSdkVersion:'37'\n"

def signed(v2=False, v3=True, cert=CERT):
    return f"Verifies\nVerified using v2 scheme (APK Signature Scheme v2): {str(v2).lower()}\nVerified using v3 scheme (APK Signature Scheme v3): {str(v3).lower()}\nNumber of signers: 1\nSigner #1 certificate SHA-256 digest: {cert}\n"


class SignedToolchainTest(unittest.TestCase):
    def test_current_and_historical_badging(self):
        for x in (BADGING, BADGING.replace("minSdkVersion", "sdkVersion")):
            self.assertEqual(m.parse_badging(x)["min_sdk"], 29)

    def test_badging_wrong_or_missing_sdk(self):
        for x in (BADGING.replace("minSdkVersion:'29'", ""), BADGING.replace("'29'", "'28'"),
                  BADGING.replace("'29'", "'291'"), BADGING+"sdkVersion:'29'\n",
                  BADGING+"minSdkVersion:'30'\n"):
            with self.subTest(x=x), self.assertRaises(ValueError):
                m.parse_badging(x)

    def test_wrong_or_duplicate_identity(self):
        for x in (BADGING.replace("com.darkline.phone", "com.other"),
                  BADGING.replace("versionCode='1'", "versionCode='2'"),
                  BADGING.replace("versionName='1.0.0'", "versionName='1.0.1'"),
                  BADGING.replace("versionCode='1'", "versionCode='1' versionCode='1'"),
                  BADGING+BADGING):
            with self.subTest(x=x), self.assertRaises(ValueError):
                m.parse_badging(x)

    def test_v3_normal_and_v2_range(self):
        self.assertEqual(m.parse_verification(signed(), 3), CERT)
        self.assertEqual(m.parse_verification(signed(True, False), 2), CERT)

    def test_missing_or_false_scheme(self):
        for x in (signed(), signed(True, False).replace("Verified using v2", "Ignored v2"),
                  signed(True, False)+"Verified using v2 scheme (APK Signature Scheme v2): false\n"):
            with self.subTest(x=x), self.assertRaises(ValueError):
                m.parse_verification(x, 2)
        with self.assertRaises(ValueError):
            m.parse_verification(signed(True, False), 3)

    def test_malformed_signer_verification(self):
        for x in (signed().replace("Verifies", "DOES NOT VERIFY"), signed().replace("signers: 1", "signers: 2"),
                  signed().replace(CERT, "bogus"), signed()+f"Signer #2 certificate SHA-256 digest: {CERT}\n",
                  signed()+"Number of signers: 2\n"):
            with self.subTest(x=x), self.assertRaises(ValueError):
                m.parse_verification(x, 3)

    def test_both_ranges_mandatory_and_bound_to_same_apk(self):
        with tempfile.TemporaryDirectory() as d:
            apk = pathlib.Path(d)/"fixture.apk"
            apk.write_bytes(b"synthetic parser fixture")
            with patch.object(m, "tool_output", side_effect=[BADGING, signed(), signed(True, False), ""]) as tool:
                r = m.verify(pathlib.Path(d), apk, CERT)
            self.assertTrue(r["normal_manifest_range_v3_verified"])
            self.assertTrue(r["v2_block_verified"])
            self.assertFalse(r["api24_27_runtime_verified"])
            self.assertFalse(r["publication_authorized"])
            calls = [a.args[1] for a in tool.call_args_list]
            self.assertEqual(calls[1][1:-1], ["verify", "--verbose", "--print-certs"])
            self.assertEqual(calls[2][1:-1], ["verify", "--min-sdk-version", "24", "--max-sdk-version", "27", "--verbose", "--print-certs"])
            self.assertTrue(all(row[-1] == apk for row in calls))
            for results in ([BADGING, signed(cert="b"*64)],
                            [BADGING, signed(), signed(True, False, "b"*64)],
                            [BADGING, signed(), signed(False, False)]):
                with patch.object(m, "tool_output", side_effect=results), self.assertRaises(ValueError):
                    m.verify(pathlib.Path(d), apk, CERT)


if __name__ == "__main__":
    unittest.main()
