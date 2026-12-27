"""Synthetic source transport tests. No external downloads or signing."""
import importlib.util,io,json,pathlib,stat,tempfile,unittest,zipfile
from unittest import mock
import urllib.error
P=pathlib.Path(__file__).with_name("materialize-release-supplement.py")
S=importlib.util.spec_from_file_location("supp",P);m=importlib.util.module_from_spec(S);S.loader.exec_module(m)
class MaterializerTests(unittest.TestCase):
    def setUp(self):
        td=tempfile.TemporaryDirectory();self.addCleanup(td.cleanup);self.root=pathlib.Path(td.name)
        self.commit="1"*40;self.coordinate="example:artifact:1";self.aid=self.coordinate+"/artifact.jar/"+"2"*64
        self.sig={"sha256":"3"*64,"data":{"external_artifacts":{self.aid:{"coordinate":self.coordinate,"sha256":"2"*64,"size":10}}}}
    def ziprow(self,entries,approved):
        b=io.BytesIO()
        with zipfile.ZipFile(b,"w") as z:
            for name,body,mode in entries:
                info=zipfile.ZipInfo(name);info.external_attr=mode<<16;z.writestr(info,body)
        self.wire=b.getvalue()
        return {"id":"source","kind":"zip","url":"https://repo.maven.apache.org/maven2/example/artifact/1/artifact-1-sources.jar","transport_size":len(self.wire),"transport_sha256":m.sha(self.wire),"members":[{"path":n,"size":len(v),"sha256":m.sha(v),"target":"src/"+n} for n,v in approved]}
    def lock(self,row):
        return {"schema":"darkline-release-source-supplement-lock-v1","app_commit":self.commit,"runtime_signature_sha256":self.sig["sha256"],"artifact_bindings":{self.aid:{"coordinate":self.coordinate,"binary_sha256":"2"*64,"binary_size":10,"source_ids":["source"]}},"inputs":[row]}
    def go(self,row,name):
        inputs,targets=m.lock_rows(self.lock(row),self.sig,self.commit)
        out=self.root/name;m.materialize(inputs,targets,out,lambda r,p:p.write_bytes(self.wire));return out
    def test_verified_exact_text_and_service_descriptor(self):
        entries=[("Source.kt",b"// source",stat.S_IFREG|0o644),("META-INF/services/example.Provider",b"example.Implementation\n",stat.S_IFREG|0o644)]
        # Preserve exact service descriptor path in supplement as well.
        row=self.ziprow(entries,[(n,b) for n,b,_ in entries]);row["members"][1]["target"]="META-INF/services/example.Provider"
        out=self.go(row,"ok");self.assertEqual((out/"src/Source.kt").read_bytes(),b"// source")
    def test_unexpected_traversal_symlink_and_private_key(self):
        valid=("Source.java",b"// source",stat.S_IFREG|0o644)
        for i,bad in enumerate([("extra.java",b"unexpected",stat.S_IFREG),("../escape.java",b"escape",stat.S_IFREG),("link.java",b"Source.java",stat.S_IFLNK),("bad.mp3",b"not fetched",stat.S_IFREG)]):
            row=self.ziprow([valid,bad],[(valid[0],valid[1])])
            with self.assertRaises(ValueError):self.go(row,"bad"+str(i))
        p=("Secret.txt",b"-----BEGIN PRIVATE KEY-----\nsynthetic forbidden marker\n",stat.S_IFREG)
        row=self.ziprow([p],[(p[0],p[1])])
        with self.assertRaises(ValueError):self.go(row,"private")
    def test_transport_hash_and_member_hash_and_artifact_binding(self):
        row=self.ziprow([("Source.java",b"// source",stat.S_IFREG)], [("Source.java",b"// source")])
        row["transport_sha256"]="a"*64
        with self.assertRaises(ValueError):self.go(row,"badwire")
        row["transport_sha256"]=m.sha(self.wire);row["members"][0]["sha256"]="b"*64
        with self.assertRaises(ValueError):self.go(row,"badmember")
        row["members"][0]["sha256"]=m.sha(b"// source")
        original=row["url"];row["url"]="https://repo.maven.apache.org/maven2/other/artifact/1/artifact-1-sources.jar"
        with self.assertRaises(ValueError):m.lock_rows(self.lock(row),self.sig,self.commit)
        row["url"]=original;lock=self.lock(row);lock["artifact_bindings"][self.aid]["binary_sha256"]="c"*64
        with self.assertRaises(ValueError):m.lock_rows(lock,self.sig,self.commit)
    def test_only_reviewed_graphics_map_path(self):
        symbol="graphics-path-release-inputs/graphics/graphics-path/src/main/cpp/libandroidx.graphics.path.map"
        self.assertEqual(m.safe(symbol).as_posix(),symbol)
        with self.assertRaises(ValueError):m.text_payload(symbol,b"fake map")
        with self.assertRaises(ValueError):m.safe("other/unreviewed.map")
    def test_urls_fail_closed(self):
        for url in ("http://repo.maven.apache.org/maven2/a-sources.jar","https://example.com/a-sources.jar","https://repo.maven.apache.org/maven2/a/../b-sources.jar","https://repo.maven.apache.org/maven2/a.jar","https://raw.githubusercontent.com/o/r/main/LICENSE","https://user@repo.maven.apache.org/maven2/a-sources.jar"):
            with self.assertRaises(ValueError):m.approved_url(url,"zip" if "maven" in url or "example" in url else "text")
        with self.assertRaises(ValueError):m.approved_url("https://repo.maven.apache.org/maven2/com/googlecode/libphonenumber/libphonenumber/9.0.46/libphonenumber-9.0.46-sources.jar","zip")
        self.assertTrue(m.approved_url("https://android.googlesource.com/platform/repo/+/"+"1"*40+"/LICENSE?format=TEXT","gitiles-text"))
    def test_exact_decoded_gitiles_text(self):
        import base64,hashlib
        source=b"public source notice\n";self.wire=base64.b64encode(source)+b"\n"
        row={"id":"source","kind":"gitiles-text","url":"https://android.googlesource.com/platform/repo/+/"+"1"*40+"/LICENSE?format=TEXT","target":"LICENSE","size":len(source),"sha256":m.sha(source),"git_blob_sha1":hashlib.sha1(f"blob {len(source)}\0".encode()+source).hexdigest()}
        out=self.root/"gitiles"
        m.materialize({"source":row},{"LICENSE":{"size":len(source),"sha256":m.sha(source),"mode":420}},out,lambda r,p:p.write_bytes(self.wire))
        self.assertEqual((out/"LICENSE").read_bytes(),source)
    def test_transient_retry_same_pinned_row_and_partial_reset(self):
        row={"id":"synthetic","url":"https://repo.maven.apache.org/maven2/synthetic/synthetic/1/synthetic-1-sources.jar"}
        destination=self.root/"transport";calls=[]
        def attempt(r,p):
            self.assertIs(r,row);self.assertFalse(p.exists())
            calls.append(1)
            if len(calls)==1:
                p.write_bytes(b"partial")
                raise urllib.error.HTTPError(row["url"],503,"synthetic overload",{},None)
            p.write_bytes(b"reviewed")
        with mock.patch.object(m,"download_once",side_effect=attempt),mock.patch.object(m.time,"sleep") as sleep:
            m.download(row,destination)
        self.assertEqual(destination.read_bytes(),b"reviewed")
        self.assertEqual(len(calls),2);sleep.assert_called_once_with(2)
    def test_no_retry_identity_redirect_or_404(self):
        row={"id":"synthetic","url":"https://repo.maven.apache.org/maven2/synthetic/synthetic/1/synthetic-1-sources.jar"}
        for exc in (ValueError("source transport bytes differ"),ValueError("source URL redirected"),urllib.error.HTTPError(row["url"],404,"not found",{},None)):
            with mock.patch.object(m,"download_once",side_effect=exc) as call,mock.patch.object(m.time,"sleep") as sleep:
                with self.assertRaises(type(exc)):m.download(row,self.root/"transport")
                call.assert_called_once();sleep.assert_not_called()
if __name__=="__main__":unittest.main()
