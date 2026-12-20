"""Remove upstream build-home prefixes from the unsigned development APK before alignment."""
import hashlib
from pathlib import Path
import re
import sys
import zipfile

PREFIX = re.compile(
    rb"(?:/(?:home|Users)/[A-Za-z0-9_.-]+/"
    rb"|[A-Za-z]:\\(?:[A-Za-z0-9_.-]+\\)+"
    rb"|[A-Za-z]:/(?:Users|home)/[A-Za-z0-9_.-]+/)"
)
REPLACEMENTS = {"libvosk.so": b"/build/native/", "libjnidispatch.so": b"/build/android/"}
EXPECTED = {
    "libvosk.so": (b"travis/vosk-api/", 11, {"arm64-v8a", "armeabi-v7a", "x86", "x86_64"}),
    "libjnidispatch.so": (b"src/jnalib/", 1, {"armeabi", "armeabi-v7a", "x86", "x86_64"}),
}


def prepare(source, destination):
    if source.resolve() == destination.resolve():
        raise ValueError("Use a separate unsigned output file")
    processed = set()
    hashes = {}
    with zipfile.ZipFile(source) as src, zipfile.ZipFile(destination, "w") as dest:
        for item in src.infolist():
            name = item.filename
            if name in hashes or name.upper().endswith((".RSA", ".DSA", ".EC", ".SF")):
                raise ValueError("Expected unique entries in an unsigned APK")
            data = src.read(item)
            matches = list(PREFIX.finditer(data))
            if matches:
                lib = Path(name).name
                suffix, count, abis = EXPECTED[lib]
                abi = Path(name).parent.name
                if name != f"lib/{abi}/{lib}" or abi not in abis or len(matches) != count:
                    raise ValueError(f"Review new upstream library layout in {name}")
                if any(len(m.group()) != len(REPLACEMENTS[lib]) or not data.startswith(suffix, m.end()) for m in matches):
                    raise ValueError(f"Unexpected source prefix in {name}")
                data = PREFIX.sub(REPLACEMENTS[lib], data)
                processed.add((abi, lib))
            hashes[name] = hashlib.sha256(data).digest()
            item.extra = b""
            dest.writestr(item, data)
    if processed != {(abi, lib) for lib, (_, _, abis) in EXPECTED.items() for abi in abis}:
        raise ValueError("Review native dependencies before signing")
    with zipfile.ZipFile(destination) as result:
        if any(hashlib.sha256(result.read(n)).digest() != digest for n, digest in hashes.items()):
            raise ValueError("Package contents changed during repacking")
    print(f"Checked {len(hashes)} entries and normalized {len(processed)} native library paths")


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit("usage: prepare_dev_apk.py SOURCE_APK DESTINATION_APK")
    prepare(Path(sys.argv[1]), Path(sys.argv[2]))
