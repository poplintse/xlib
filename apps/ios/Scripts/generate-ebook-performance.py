#!/usr/bin/env python3
"""Generate original redistributable device stress samples, never user books.

The optional RAR 6 encoder is a separately licensed developer tool, not a
runtime dependency. No encoder is downloaded or distributed by this script.
"""
import argparse
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import random
import shutil
import struct
import subprocess
import tempfile
import zlib
import zipfile

ROOT = Path(__file__).resolve().parents[3]
import sys
sys.dont_write_bytecode = True


def chunk(kind, data):
    return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))


def png(width, height, noise=False, seed=141):
    compressor = zlib.compressobj(1)
    rng = random.Random(seed)
    body = bytearray()
    for row in range(height):
        pixels = rng.randbytes(width * 3) if noise else bytes([row % 251, 125, 200]) * width
        body.extend(compressor.compress(b"\0" + pixels))
    body.extend(compressor.flush())
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", bytes(body)) + chunk(b"IEND", b""))


def archive(path, image, pages):
    with zipfile.ZipFile(path, "w", compression=zipfile.ZIP_STORED) as output:
        for page in range(pages):
            info = zipfile.ZipInfo(f"pages/{page:04}.png", (2026, 1, 1, 0, 0, 0))
            output.writestr(info, image)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--rar-tool", type=Path, required=True)
    args = parser.parse_args()
    destination = args.output.resolve()
    destination.mkdir(parents=True, exist_ok=True)
    fixtures = ROOT / "contracts/fixtures/documents"
    for name in ["comic-basic.cbz", "comic-basic-rar5.cbr", "kindle-huff.mobi", "kindle-kf8.azw3", "kindle-mixed.mobi"]:
        shutil.copyfile(fixtures / name, destination / name)
    image = png(768, 1024, noise=True)
    archive(destination / "comic-large.cbz", image, 96)
    archive(destination / "comic-giant.cbz", png(4000, 20000), 3)
    with tempfile.TemporaryDirectory(prefix="xlib-device-rar-") as temporary:
        folder = Path(temporary)
        pages = folder / "pages"
        pages.mkdir()
        for page in range(96):
            (pages / f"{page:04}.png").write_bytes(image)
        for item in [pages, *pages.iterdir()]:
            item.chmod(0o755 if item.is_dir() else 0o644)
            os.utime(item,(1767225600,1767225600))
        output = folder / "solid.cbr"
        subprocess.run([str(args.rar_tool.resolve()), "a", "-cfg-", "-ma4", "-s", "-m3", "-mt1", "-ts-", "-r", "-idq", str(output), "pages"], cwd=folder, check=True)
        spec = importlib.util.spec_from_file_location("rar_fixture", ROOT / "scripts/generate-rar4-solid-fixture.py")
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        (destination / "comic-solid-large.cbr").write_bytes(module.canonical_names(output.read_bytes()))
    module_url = (ROOT / "packages/kindle-core/test/fixtures.mjs").as_uri()
    js = f"""
import {{ mobi }} from {json.dumps(module_url)};
import {{ writeFileSync }} from 'node:fs';
import {{ createHash }} from 'node:crypto';
const head='<html><body><h1 id="toc">Contents</h1><mbp:pagebreak/><h1 id="one">Large original chapter</h1>';
for (const [name, count, images, repetitions] of [['kindle-performance-long.mobi',4000,false,8],['kindle-performance-images.mobi',2000,true,1],['kindle-performance-limit.mobi',18000,false,1]]) {{
 let html=head;
 for(let i=0;i<count;i++) html+='<p>DOCNEEDLE Original CC0 paragraph '+i+' '+createHash('sha256').update(String(i)).digest('hex').repeat(repetitions)+' Unicode 中文 😀 é.</p>'+(images&&i%4===0?'<img recindex="1"/>':'');
 writeFileSync({json.dumps(str(destination))}+'/'+name,mobi(2,false,html+'</body></html>'));
}}
"""
    subprocess.run(["node", "--input-type=module", "-e", js], check=True)
    with tempfile.TemporaryDirectory(prefix="xlib-kindle-images-") as temporary:
        for index in range(128):
            (Path(temporary) / f"{index}.png").write_bytes(png(128,192,noise=True,seed=index))
        illustrated = f"""
import {{ mobi }} from {json.dumps(module_url)};
import {{ readFileSync, writeFileSync }} from 'node:fs';
let html='<html><body><h1 id="toc">Contents</h1><mbp:pagebreak/><h1 id="one">Illustrated chapter</h1>';
for(let i=0;i<512;i++) html+='<p>DOCNEEDLE Image '+i+' Unicode 😀 中文.</p><img recindex="'+(i%128+1)+'"/>';
const source=mobi(1,false,html+'</body></html>'), count=source.readUInt16BE(76), records=[];
for(let i=0;i<count-1;i++) records.push(source.subarray(source.readUInt32BE(78+i*8),source.readUInt32BE(86+i*8)));
for(let i=0;i<128;i++) records.push(readFileSync({json.dumps(temporary)}+'/'+i+'.png'));
const header=Buffer.alloc(78+records.length*8+2);source.copy(header,0,0,78);header.writeUInt16BE(records.length,76);
let offset=header.length;records.forEach((record,i)=>{{header.writeUInt32BE(offset,78+i*8);header.writeUIntBE(i+1,83+i*8,3);offset+=record.length;}});
writeFileSync({json.dumps(str(destination / 'kindle-performance-illustrated.mobi'))},Buffer.concat([header,...records]));
"""
        subprocess.run(["node","--input-type=module","-e",illustrated],check=True)
    samples = {}
    for path in sorted(destination.iterdir()):
        if path.suffix in {".cbz", ".cbr", ".mobi", ".azw3"}:
            data = path.read_bytes()
            samples[path.name] = {"bytes": len(data), "sha256": hashlib.sha256(data).hexdigest()}
    manifest = {"license": "New generated stress samples: CC0-1.0. Copied contract fixtures retain their original redistribution licenses.", "samples": samples,
                "notes": ["Large comics: 96 distinct page paths reusing one deterministic 768x1024 noise PNG; 216 MiB expanded image data, not 96 unique artworks.",
                          "Giant comic: three 4000x20000 PNGs (80 MP each).",
                          "Image-heavy Kindle: 500 placements of one shared 1x1 image, not 500 unique large resources.",
                          "Illustrated Kindle: 512 placements of 128 distinct 128x192 noise PNG resources.",
                          "RAR4 genuine solid compression; compressed bodies unchanged after filename separator canonicalization."]}
    (destination.parent / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")
    print(json.dumps(manifest, indent=2))


if __name__ == "__main__":
    main()
