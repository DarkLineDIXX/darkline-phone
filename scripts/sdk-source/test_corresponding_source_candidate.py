"""Source-only candidate checks: synthetic text fixtures, never release evidence."""
import importlib.util, pathlib, tempfile, unittest
S=pathlib.Path(__file__).with_name("build-corresponding-source-candidate.py")
spec=importlib.util.spec_from_file_location("candidate",S);candidate=importlib.util.module_from_spec(spec);spec.loader.exec_module(candidate)

class CandidateTests(unittest.TestCase):
    def test_reject_unsafe_opaque_and_secret_paths(self):
        for n in ("../escape","/abs","a/../x","a\\b","x/model.pth","demo.wav","generated.belr","private.jks",".git/config","app/local.properties"):
            with self.subTest(n=n),self.assertRaises(ValueError):candidate.safe(n)
    def test_reject_nontext_lfs_private_key(self):
        for b in (b"a\x00b",b"version https://git-lfs.github.com/spec/v1\n",b"-----BEGIN PRIVATE KEY-----\n"):
            with self.subTest(b=b),self.assertRaises(ValueError):candidate.text_bytes("source.c",b)
    def test_pack_source_digest_and_reproducible_archive(self):
        with tempfile.TemporaryDirectory() as d:
            d=pathlib.Path(d);p=d/"src";p.mkdir()
            pack=candidate.Pack(p)
            pack.add("source/main.c",b"int main(void){return 0;}\n","synthetic")
            pack.add("source/LICENSE",b"Synthetic text notice\n","synthetic")
            a=d/"a.tar.gz";b=d/"b.tar.gz"
            candidate.create_archive(p,a,pack.files);candidate.create_archive(p,b,pack.files)
            self.assertEqual(candidate.sha(a.read_bytes()),candidate.sha(b.read_bytes()))
            with self.assertRaises(ValueError):pack.add("source/main.c",b"x","duplicate")
    def test_archive_rejects_changed_source(self):
        with tempfile.TemporaryDirectory() as d:
            d=pathlib.Path(d);p=d/"src";p.mkdir();pack=candidate.Pack(p)
            pack.add("main.c",b"int a;\n","synthetic")
            (p/"main.c").write_bytes(b"int b;\n")
            with self.assertRaises(ValueError):candidate.create_archive(p,d/"candidate.tar.gz",pack.files)
    def test_exact_payload_hash_cannot_be_forged(self):
        with tempfile.TemporaryDirectory() as d:
            p=pathlib.Path(d);data=b"int i;\n";(p/"x.c").write_bytes(data)
            good={"size":len(data),"git_blob_sha":candidate.blob(data),"sha256":candidate.sha(data)}
            self.assertEqual(candidate.verify_payload(p,"x.c",good),data)
            with self.assertRaises(ValueError):candidate.verify_payload(p,"x.c",{**good,"sha256":"0"*64})
    def test_extra_or_symlink_component_inventory(self):
        with tempfile.TemporaryDirectory() as d:
            root=pathlib.Path(d);src=root/"component/source";src.mkdir(parents=True);(src/"x.c").write_text("int i;\n")
            (src/"extra.c").write_text("int extra;\n")
            p=root/"pack";p.mkdir();pack=candidate.Pack(p)
            data=(src/"x.c").read_bytes()
            r={"path":"x.c","size":len(data),"git_blob_sha":candidate.blob(data),"sha256":candidate.sha(data)}
            with self.assertRaises(ValueError):candidate.component(root,"component",{"files":[r]},{"x.c":r},pack,[])
            (src/"extra.c").unlink();(src/"link").symlink_to(src/"x.c")
            with self.assertRaises(ValueError):candidate.inventory(src)
    def test_wrapper_license_requires_explicit_headers_and_retains_exception(self):
        with tempfile.TemporaryDirectory() as d:
            root=pathlib.Path(d);pack=candidate.Pack(root)
            for rel,header in {
                "mswebrtc/source/mswebrtc.c":"GNU General Public License, version 2 or any later version",
                "mswebrtc/source/vad.cc":"GNU General Public License, version 2 or any later version",
                "mswebrtc/source/aec3.cc":"GNU Affero General Public License, version 3 or any later version",
                "mswebrtc/source/mswebrtc_aec3.cc":"GNU Affero General Public License, version 3 or any later version",
                "msaaudio/source/msaaudio.cpp":"GNU General Public License, version 3 or any later version",
                "ms2-rnnoise-extension/source/src/audiofilters/msnoisesuppressor.c":"GNU Affero General Public License, version 3 or any later version",
                "mswebrtc/source/mswebrtc_aec3.h":"synthetic header requiring review",
                "liblinphone/source/libxsd/LICENSE":"synthetic license",
                "liblinphone/source/libxsd/FLOSSE":"synthetic exception",
            }.items():
                pack.add("native-cache/"+rel,header.encode(),"synthetic")
            candidate.wrapper_license_evidence(root,pack)
            evidence=candidate.json_file(root,"evidence/wrapper-license-evidence.json")
            self.assertTrue(evidence["native-cache/liblinphone/source/libxsd/FLOSSE"]["requires_responsible_license_review"])
            (root/"native-cache/mswebrtc/source/mswebrtc.c").write_text("missing explicit or-later header")
            with self.assertRaisesRegex(ValueError,"explicit wrapper file license header differs"):
                candidate.wrapper_license_evidence(root,pack)
    def test_old_or_mismatched_chain_refused(self):
        with tempfile.TemporaryDirectory() as d:
            root=pathlib.Path(d);p=root/"pack";p.mkdir();pack=candidate.Pack(p)
            (root/"sdk-derived-chain.json").write_text('{"app_commit":"'+("a"*40)+'","source_package_complete":false,"public_release_approved":false,"abis":["arm64-v8a"]}')
            with self.assertRaises(ValueError):candidate.report_receipts(root,"b"*40,pack)

if __name__=="__main__":unittest.main()
