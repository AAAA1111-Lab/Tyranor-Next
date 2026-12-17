"""Check both krkrsdl3 release binaries in the final APK against the Gradle pins."""

import hashlib
import io
import lzma
from pathlib import Path
import sys
from zipfile import ZipFile


LOCK = Path(__file__).resolve().parents[1] / "gradle/krkrsdl3.properties"
PACK = "assets/engine-runtime/krkrsdl3.zip.xz"
SDL = "lib/arm64-v8a/libSDL3.so"
ENGINE = "libkrkrsdl3.so"


def verify(apk, pins):
    with ZipFile(apk) as package:
        names = package.namelist()
        libs = [name for name in names if name.endswith(("/libSDL3.so", "/" + ENGINE))]
        if libs != [SDL] or names.count(PACK) != 1:
            raise SystemExit(f"{apk}: unexpected krkrsdl3 layout: {libs}, packs={names.count(PACK)}")
        with ZipFile(io.BytesIO(lzma.decompress(package.read(PACK)))) as pack:
            if pack.namelist() != [ENGINE]:
                raise SystemExit(f"{apk}: unexpected pack entries: {pack.namelist()}")
            for archive, entry in ((package, SDL), (pack, ENGINE)):
                actual = hashlib.sha256(archive.read(entry)).hexdigest()
                if actual != pins[Path(entry).name]:
                    raise SystemExit(f"{apk}: {entry} SHA-256 mismatch: {actual}")
    print(f"{apk}: verified krkrsdl3 and SDL3 ({pins['release']})")


if __name__ == "__main__":
    if len(sys.argv) < 2:
        raise SystemExit("usage: check-krkrsdl3-runtime.py APK [APK ...]")
    pins = dict(line.split("=", 1) for line in LOCK.read_text().splitlines() if line and not line.startswith("#"))
    for apk in sys.argv[1:]:
        verify(apk, pins)
