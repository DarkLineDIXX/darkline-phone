#!/usr/bin/env python3
import io
import json
import pathlib
import tempfile
import tarfile
import unittest
import sdk_reuse as sdk
import prepare_source11 as source
import diagnostics_status as diag


class Source11Tests(unittest.TestCase):
    def test_graph_only_commit_may_change(self):
        old={"app_commit":sdk.SOURCE,"components":{"a":[1,2]},"artifact":{"sha256":"0"*64}}
        c="1"*40
        expected=source.compare_runtime(old,dict(old,app_commit=c),c)
        reordered={"artifact":{"sha256":"0"*64},"components":{"a":[1,2]},"app_commit":c}
        self.assertEqual(source.compare_runtime(old,reordered,c),expected)
        self.assertEqual(expected,source.json_bytes(dict(old,app_commit=c)))
        with self.assertRaises(ValueError):source.compare_runtime(old,dict(old,app_commit=c,components={"a":[1]}),c)
        with self.assertRaises(ValueError):source.compare_runtime(old,dict(old,app_commit=c,artifact={"sha256":"1"*64}),c)
        with self.assertRaises(ValueError):source.compare_runtime(old, old,c)

    def test_deterministic_original_source_payload(self):
        with tempfile.TemporaryDirectory() as raw:
            d=pathlib.Path(raw);orig=d/"old.tar.gz";current=d/"app.kt";current.write_bytes(b"current source")
            native=b"previous exact native source"
            with tarfile.open(orig,"w:gz") as tf:
                m=tarfile.TarInfo("cache/x.c");m.size=len(native);m.mode=0o644
                tf.addfile(m,io.BytesIO(native))
            rows={"cache/x.c":{"path":"cache/x.c","mode":420,"size":len(native),"sha256":sdk.sha(native)},
                  "app/app.kt":{"path":"app/app.kt","mode":420,"size":len(current.read_bytes()),"sha256":sdk.sha(current.read_bytes())}}
            local={"app/app.kt":(current,rows["app/app.kt"])}
            extra={"RELEASE-SOURCE-INVENTORY.json":b"{}\n"}
            source.make_tar(d/"a.tar.gz",rows,local,orig,{"cache/x.c":rows["cache/x.c"]},extra)
            source.make_tar(d/"b.tar.gz",rows,local,orig,{"cache/x.c":rows["cache/x.c"]},extra)
            self.assertEqual(sdk.row(d/"a.tar.gz"),sdk.row(d/"b.tar.gz"))
            with tarfile.open(d/"a.tar.gz","r:gz") as tf:
                self.assertEqual(tf.extractfile("cache/x.c").read(),native)
                self.assertEqual(tf.extractfile("app/app.kt").read(),current.read_bytes())
            current.write_bytes(b"changed")
            with self.assertRaises(ValueError):source.make_tar(d/"c.tar.gz",rows,local,orig,{},extra)

    def test_diagnostics_exact_actual_status_parser(self):
        lines=[]
        for method in sorted(diag.METHODS):
            for code in (1,0):
                lines += ["INSTRUMENTATION_STATUS: class="+diag.CLASS,"INSTRUMENTATION_STATUS: test="+method,"INSTRUMENTATION_STATUS: numtests=4","INSTRUMENTATION_STATUS_CODE: "+str(code)]
        lines.append("INSTRUMENTATION_CODE: -1")
        text="\n".join(lines)
        self.assertEqual(set(diag.parse(text)),diag.METHODS)
        with self.assertRaises(ValueError):diag.parse(text.replace("STATUS_CODE: 0","STATUS_CODE: -3",1))
        with self.assertRaises(ValueError):diag.parse(text.replace("INSTRUMENTATION_CODE: -1","INSTRUMENTATION_CODE: 0"))
    def test_unverified_reuse_rejected(self):
        with tempfile.TemporaryDirectory() as raw:
            p=pathlib.Path(raw)/"receipt.json"
            p.write_text(json.dumps({"schema":"darkline-immutable-sdk-reuse-v1","app_commit":"1"*40,"native_source_commit":sdk.SOURCE,"reviewed_controls_commit":sdk.CONTROLS,"native_inputs_unchanged":True,"cache_bytes_verified":False}))
            with self.assertRaises(ValueError):source.verify_reuse(p,"1"*40)


if __name__=="__main__":unittest.main()
