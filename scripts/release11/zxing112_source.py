#!/usr/bin/env python3
"""One independently reviewed ZXing core extension for the 1.1.2 source bundle.
No dependency discovery, dynamic versions, native SDK, or binary redistribution.
All network URLs, transport bytes and selected runtime binary bytes are pinned.
"""
import hashlib,io,stat,urllib.request,zipfile
from pathlib import PurePosixPath
COORD="com.google.zxing:core:3.5.3"
BINARY_NAME="core-3.5.3.jar"
BINARY={"size":607650,"sha256":"8d8064c1636fdaef7189dd9055c7d59950a8940a12f2293956446ec3c109fd82"}
AID=COORD+"/"+BINARY_NAME+"/"+BINARY["sha256"]
BASE="https://repo.maven.apache.org/maven2/com/google/zxing/core/3.5.3/"
ORIGIN="https://raw.githubusercontent.com/zxing/zxing/f0f1a94439db0300ff0c4618f4e0a41aa630aeac/"
SOURCE={"id":"maven-zxing-core-3.5.3","kind":"zip","url":BASE+"core-3.5.3-sources.jar","size":507643,
        "sha256":"f983454400d73652ad5236413ba7eba48072e042982a84b10e1468506f4b28ae"}
LEGAL=(
    {"id":"zxing-3.5.3-license","kind":"raw","url":ORIGIN+"LICENSE","size":13320,
        "sha256":"3f62881f0566227a24b12e5a754cc79f39aaa94883038e95c94812e1f50af42f",
        "target":"upstream-family-license-texts/zxing/zxing/LICENSE","mode":0o644},
    {"id":"zxing-3.5.3-notice","kind":"raw","url":ORIGIN+"NOTICE","size":664,
        "sha256":"4db4b60aace29ec6c5c4f13ca9cac1930d3c0c54bcc67dceead0c10771120e66",
        "target":"upstream-family-license-texts/zxing/zxing/NOTICE","mode":0o644},
)
ALLOWED_META={"META-INF/MANIFEST.MF","META-INF/maven/com.google.zxing/core/pom.xml","META-INF/maven/com.google.zxing/core/pom.properties"}
def need(ok,reason):
    if not ok:raise ValueError(reason)
def hash_bytes(data):return hashlib.sha256(data).hexdigest()
def checked_fetch(spec,fetch=None):
    if fetch is not None:
        data=fetch(spec)
    else:
        error=None
        for _ in range(3):
            try:
                with urllib.request.urlopen(spec["url"],timeout=45) as response:
                    # No unreviewed transport mutations or redirect host.
                    need(response.geturl()==spec["url"],"ZXing unexpected source transport redirect")
                    data=response.read(spec["size"]+1)
                need(len(data)==spec["size"] and hash_bytes(data)==spec["sha256"],"ZXing exact reviewed official source bytes")
                return data
            except (OSError,ValueError) as exc:error=exc
        raise ValueError("Reviewed ZXing source unavailable or digest mismatch") from error
    need(type(data) is bytes and len(data)==spec["size"] and hash_bytes(data)==spec["sha256"],"ZXing exact reviewed official source bytes")
    return data
def text_only(data):
    need(b"\0" not in data and not any(marker in data for marker in (b"-----BEGIN PRIVATE KEY-----",b"-----BEGIN RSA PRIVATE KEY-----",b"-----BEGIN OPENSSH PRIVATE KEY-----")),"ZXing unexpected binary or private key data")
    data.decode("utf-8")
def source_members(data):
    files={};seen=set();total=0;java=0
    with zipfile.ZipFile(io.BytesIO(data)) as z:
        for info in z.infolist():
            n=info.filename;parts=PurePosixPath(n).parts
            need(n and not n.startswith("/") and "\\" not in n and ".." not in parts and n.rstrip("/")=="/".join(parts)
                 and n not in seen and not info.flag_bits&1,"ZXing unsafe/duplicate encrypted source member")
            seen.add(n);mode=info.external_attr>>16
            if info.is_dir():
                need(stat.S_IFMT(mode) in (0,stat.S_IFDIR) and info.file_size==0,"ZXing invalid directory")
                continue
            need(stat.S_IFMT(mode) in (0,stat.S_IFREG) and 0<=info.file_size<=1_000_000,"ZXing nonregular or oversized source member")
            is_java=n.startswith("com/google/zxing/") and n.endswith(".java")
            need(is_java or n in ALLOWED_META,"ZXing unreviewed source member")
            raw=z.read(info);total+=len(raw)
            need(len(raw)==info.file_size and total<=8_000_000,"ZXing source expansion bound")
            text_only(raw)
            target="maven-sources/com/google/zxing/core/3.5.3/"+n
            files[target]=raw;java+=int(is_java)
    need(len(seen)==279 and java>=200 and len(files)<=279,"ZXing exact reviewed classifier entry count")
    return files
def extend(raw,old,lock,index,rows,fetch=None):
    selected=[x for x in raw["artifacts"] if x["coordinate"]==COORD]
    need(any(x.get("coordinate")==COORD for x in raw["components"]) and selected and all(
        x["filename"]==BINARY_NAME and {"size":x["size"],"sha256":x["sha256"]}==BINARY for x in selected),"ZXing actual selected exact reviewed artifact")
    need(COORD not in old["components"] and AID not in old["external_artifacts"],"unexpected preexisting ZXing historical binding")
    data=source_members(checked_fetch(SOURCE,fetch));records=[]
    for path,payload in sorted(data.items()):
        records.append({"member":path.removeprefix("maven-sources/com/google/zxing/core/3.5.3/"),"target":path,"mode":0o644,"size":len(payload),"sha256":hash_bytes(payload)})
    inputs=[{**SOURCE,"members":records}];blocks={}
    for spec in LEGAL:
        payload=checked_fetch(spec,fetch);text_only(payload);data[spec["target"]]=payload
        blocks[spec["sha256"]]=payload;inputs.append(dict(spec))
    extra={}
    for path,payload in data.items():
        archive_name="supplement/"+path
        need(archive_name not in rows,"ZXing supplement path overlap")
        rows[archive_name]={"path":archive_name,"mode":0o644,"size":len(payload),"sha256":hash_bytes(payload)}
        extra[archive_name]=payload
    old["components"][COORD]={"coordinate":COORD,"artifact_ids":[AID]}
    old["external_artifacts"][AID]={**BINARY,"native_entries":{},"embedded_legal_entries":{}}
    old["external_artifact_notices"][AID]={"notice_sha256":sorted(blocks),"source_classifier_url":SOURCE["url"],"original_upstream_commit":"f0f1a94439db0300ff0c4618f4e0a41aa630aeac","embedded_legal_entries":{}}
    lock["artifact_bindings"][AID]={"binary_sha256":BINARY["sha256"],"binary_size":BINARY["size"],"source_ids":[x["id"] for x in inputs]}
    lock["inputs"].extend(inputs)
    index["artifact_records"].append({"artifact_id":AID,"artifact_sha256":BINARY["sha256"],"artifact_size":BINARY["size"],
        "source_family":"zxing/zxing","source_classifier_url":SOURCE["url"],"notice_sha256":sorted(blocks),
        "source_upstream_revision":"f0f1a94439db0300ff0c4618f4e0a41aa630aeac","license":"Apache-2.0; original upstream LICENSE and NOTICE supplied"})
    return extra,blocks
