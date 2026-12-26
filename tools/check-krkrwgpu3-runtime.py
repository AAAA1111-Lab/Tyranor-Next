"""Check the resolved native KiriKiri pack and production JNI names in a final APK."""

import hashlib
import io
import lzma
from pathlib import Path
import re
import sys
from zipfile import ZipFile


METADATA = Path(__file__).resolve().parents[1] / "build/krkrwgpu3-runtime/runtime.properties"
PACK = "assets/engine-runtime/krkrwgpu3.zip.xz"
ENGINE = "libkrkrwgpu3.so"
# Looked up via GetMethodID on the Activity by nativeHostAttach.
HOST_CALLBACKS = {
    "hostShowInputBox", "hostShowMessageBox", "hostShowMenu", "hostShowFileDialog",
    "hostShowIme", "hostRequestSoftwareOutput", "hostDismissRequest", "hostCancelAll",
}
JNI = {
    "org/tvp/nativehost/NativeEngineActivity": (
        "nativeDefaultRenderer", "nativeHostAttach", "nativeHostStart", "nativeHostDestroy",
        "nativePointer", "nativeKey", "nativeText", "nativeBack", "nativeForeground",
        "nativeSurface", "nativeOnUiResult",
    ),
    "org/tvp/wgpu/EngineOutput": ("offer", "withdraw"),
    "org/tvp/wgpu/SoftwareOutput": ("offer", "withdraw"),
}


def verify(apk, pins):
    if (set(pins) != {"release", ENGINE}
            or not re.fullmatch(r"native-arm64-[0-9a-f]{7}-[0-9]+", pins["release"])
            or not re.fullmatch(r"[0-9a-f]{64}", pins[ENGINE])):
        raise SystemExit("Expected one resolved native krkrwgpu3 release")
    with ZipFile(apk) as package:
        names = package.namelist()
        libs = [name for name in names if Path(name).name in {ENGINE, "libkrkrwgpu3_graphics_bridge.so"}
                or (Path(name).name.startswith("libSDL3") and name.endswith(".so"))]
        if libs or names.count(PACK) != 1:
            raise SystemExit(f"{apk}: unexpected krkrwgpu3 layout: {libs}, packs={names.count(PACK)}")
        with ZipFile(io.BytesIO(lzma.decompress(package.read(PACK)))) as pack:
            if pack.namelist() != [ENGINE]:
                raise SystemExit(f"{apk}: unexpected pack entries: {pack.namelist()}")
            library = pack.read(ENGINE)
        actual = hashlib.sha256(library).hexdigest()
        if actual != pins[ENGINE]:
            raise SystemExit(f"{apk}: {ENGINE} SHA-256 mismatch: {actual}")
        if library[:6] != b"\x7fELF\x02\x01" or library[18:20] != b"\xb7\x00" or b"libSDL3.so\0" in library:
            raise SystemExit(f"{apk}: expected an arm64 native engine without SDL3")
        # Release CI verifies ELF symbols. Also catch mismatched Java sources/R8 names here.
        required = HOST_CALLBACKS | {f"L{cls};" for cls in JNI}
        for cls, methods in JNI.items():
            for method in methods:
                symbol = f"Java_{cls.replace('/', '_')}_{method}"
                if symbol.encode() + b"\0" not in library:
                    raise SystemExit(f"{apk}: missing {symbol}")
                required.add(method)
        for name in names:
            if re.fullmatch(r"classes[0-9]*\.dex", name):
                dex = package.read(name)
                required = {item for item in required if item.encode() + b"\0" not in dex}
        if required:
            raise SystemExit(f"{apk}: missing JNI names in DEX: {sorted(required)}")
    print(f"{apk}: verified native krkrwgpu3 ({pins['release']}, SHA-256 {actual})")


if __name__ == "__main__":
    if len(sys.argv) < 2:
        raise SystemExit("usage: check-krkrwgpu3-runtime.py APK [APK ...]")
    if not METADATA.is_file():
        raise SystemExit(f"Missing resolved runtime metadata: {METADATA}; run fetchKrkrWgpu3Runtime first")
    pins = {}
    for line in METADATA.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        key, value = line.split("=", 1)
        pins[key] = value
    for apk in sys.argv[1:]:
        verify(apk, pins)
