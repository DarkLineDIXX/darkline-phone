import hashlib
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest

p=Path(__file__).with_name("release-source-gate.py")
spec=importlib.util.spec_from_file_location("release_source_gate",p)
gate=importlib.util.module_from_spec(spec)
spec.loader.exec_module(gate)

def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()

class ReleaseSourceGateTest(unittest.TestCase):
    def setup_package(self, folder):
        fields=dict(schema="darkline-release-source-approval-v1",
                    **{k:True for k in ("source_package_complete","notices_complete",
                        "codec_rights_reviewed","rebuild_inputs_verified",
                        "sdk_runtime_bound_to_build","public_release_approved")})
        for field in ("source_bundle_sha256","notices_sha256","sdk_aar_sha256"):
            file=folder/gate.FILES[field]
            file.write_bytes(("synthetic:"+field).encode())
            fields[field]=digest(file)
        manifest=folder/gate.FILES["provenance_sha256"]
        manifest.write_text(json.dumps(dict(
            schema="darkline-sdk-build-provenance-v1",
            source_package_complete=True, app_commit="a"*40,
            sdk_coordinate="com.darkline.thirdparty:linphone-sdk-android:5.5.52-dlp.1",
            **{field:fields[field] for field in ("source_bundle_sha256","notices_sha256","sdk_aar_sha256")})))
        fields["provenance_sha256"]=digest(manifest)
        return fields

    def test_fail_closed_without_approval(self):
        with self.assertRaises(ValueError):
            gate.validate_approval({})
    
    def test_synthetic_approval_then_tamper(self):
        with tempfile.TemporaryDirectory() as tmp:
            folder=Path(tmp)
            approval=self.setup_package(folder)
            gate.validate_approval(approval)
            gate.validate_package(approval,folder,"a"*40)
            (folder/gate.FILES["sdk_aar_sha256"]).write_bytes(b"modified")
            with self.assertRaisesRegex(ValueError,"artifact changed"):
                gate.validate_package(approval,folder,"a"*40)

    def test_wrong_revision(self):
        with tempfile.TemporaryDirectory() as tmp:
            folder=Path(tmp)
            approval=self.setup_package(folder)
            with self.assertRaisesRegex(ValueError,"different app revision"):
                gate.validate_package(approval,folder,"b"*40)

    def test_provenance_only_cannot_approve(self):
        with tempfile.TemporaryDirectory() as tmp:
            folder=Path(tmp)
            approval=self.setup_package(folder)
            manifest=folder/gate.FILES["provenance_sha256"]
            obj=json.loads(manifest.read_text()); obj["source_package_complete"]=False
            manifest.write_text(json.dumps(obj))
            approval["provenance_sha256"]=digest(manifest)
            with self.assertRaisesRegex(ValueError,"provenance-only"):
                gate.validate_package(approval,folder,"a"*40)

    def test_missing_license_review_cannot_approve(self):
        with tempfile.TemporaryDirectory() as tmp:
            approval=self.setup_package(Path(tmp))
            approval["codec_rights_reviewed"]=False
            with self.assertRaisesRegex(ValueError,"not granted"):
                gate.validate_approval(approval)

if __name__=="__main__":
    unittest.main()
