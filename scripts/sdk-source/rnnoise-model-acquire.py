#!/usr/bin/env python3
"""Explicitly acquire two exact generated C model-source files; never extract opaque weights."""
from __future__ import annotations
import argparse, codecs, hashlib, json, pathlib, shutil, subprocess, tarfile, tempfile

HERE = pathlib.Path(__file__).resolve().parent
PIN = "0a8755f8e2d834eff6a54714ecc7d75f9932e845df35f8b59bc52a7cfe6e8b37"
MODEL_URL = f"https://download.linphone.org/files/rnnoise_data-{PIN}.tar.gz"
ARCHIVE_SIZE = 58603099
MEMBERS = {
    "src/rnnoise_data.c": 78003012, "src/rnnoise_data.h": 926,
    "src/rnnoise_data_little.c": 30121147, "src/rnnoise_data_little.h": 926,
    "models/rnnoise10Ga_12.pth": 11544286, "models/rnnoise10Gb_15.pth": 11544286,
}
ALLOWED = {
    "src/rnnoise_data.c": "d6021b7697677c4d2274c912975e143765552b0e6f25500aa660fdb4a9849be5",
    "src/rnnoise_data.h": "09ff880bddd0fc74a2ae0e5ec6c8d65714031b08d0c3f672493acd9e189c5855",
}

def verify_extract(archive: pathlib.Path, dest: pathlib.Path) -> None:
    assert archive.is_file() and not archive.is_symlink() and archive.stat().st_size == ARCHIVE_SIZE
    with archive.open("rb") as f:
        assert hashlib.file_digest(f, "sha256").hexdigest() == PIN, "archive sha256"
    with tarfile.open(archive, "r:gz") as t:
        # Metadata only. Reject *anything* outside the six exact known regular entries.
        members = t.getmembers()
        assert len(members) == len(MEMBERS)
        assert {m.name for m in members} == set(MEMBERS)
        assert all(m.type == tarfile.REGTYPE and m.size == MEMBERS[m.name] for m in members)
        # Never call extractfile on the little variant or .pth binary weight paths.
        for name, expected in ALLOWED.items():
            out = dest / name
            out.parent.mkdir(parents=True, exist_ok=True)
            sha = hashlib.sha256()
            count = 0
            decoder = codecs.getincrementaldecoder("utf-8")(errors="strict")
            with t.extractfile(name) as f, out.open("xb") as o:
                while chunk := f.read(1024 * 1024):
                    assert b"\0" not in chunk
                    assert not (count == 0 and chunk.startswith(b"version https://git-lfs.github.com/spec/v1"))
                    decoder.decode(chunk, final=False)
                    sha.update(chunk); count += len(chunk); o.write(chunk)
                decoder.decode(b"", final=True)
            assert count == MEMBERS[name] and sha.hexdigest() == expected
            print("verified", name, count, expected)

def main():
    a = argparse.ArgumentParser(description=__doc__)
    a.add_argument("--output", type=pathlib.Path)
    g = a.add_mutually_exclusive_group()
    g.add_argument("--archive", type=pathlib.Path)
    g.add_argument("--download", action="store_true")
    args = a.parse_args()
    plan = json.loads((HERE/"rnnoise-model-plan.json").read_text())
    assert plan["archive_sha256"] == PIN and plan["archive_size"] == ARCHIVE_SIZE
    assert plan["members"] == MEMBERS and plan["url"] == MODEL_URL
    assert {x["path"]: x["sha256"] for x in plan["extracted"]} == ALLOWED
    if args.output is None:
        assert not args.download and args.archive is None
        print(json.dumps(plan, indent=2)); return
    assert not args.output.exists() and not args.output.is_symlink()
    assert args.download or args.archive is not None, "select explicit approved model retrieval"
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix=".rnnoise-model-", dir=args.output.parent) as work:
        root = pathlib.Path(work)
        archive = args.archive
        if args.download:
            archive = root / "model.tar.gz"
            subprocess.run(["curl", "--fail", "--silent", "--show-error", "--proto", "=https",
                            "--max-time", "600", "--max-filesize", str(ARCHIVE_SIZE), MODEL_URL,
                            "-o", str(archive)], check=True)
        staging = root / "model-source"
        staging.mkdir()
        verify_extract(archive, staging)
        (staging/"model-provenance.json").write_text(json.dumps(plan, indent=2)+"\n")
        shutil.move(str(staging), args.output)
        # TemporaryDirectory removes the mixed source/binary archive, never included in staging.

if __name__ == "__main__":
    main()
