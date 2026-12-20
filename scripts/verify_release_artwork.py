"""Verify or restore the two offline portraits, even if Android shortens resource paths."""
import os
from pathlib import Path
import re
import subprocess
import sys
from zipfile import ZipFile

PORTRAITS = ("ic_sunaro_author_avatar", "ic_dshgo_author_avatar")


def read_portraits(apk: Path) -> dict[str, bytes]:
    exe = "aapt2.exe" if os.name == "nt" else "aapt2"
    tool = Path(os.environ["ANDROID_HOME"]) / "build-tools" / "36.0.0" / exe
    resources = subprocess.check_output([tool, "dump", "resources", apk], encoding="utf-8", errors="replace")
    images = {}
    with ZipFile(apk) as package:
        for name in PORTRAITS:
            pattern = rf"drawable/{name}\s+\(nodpi\) \(file\) (res/[a-zA-Z0-9_./-]+\.jpg)"
            matches = re.findall(pattern, resources)
            if len(matches) != 1:
                raise ValueError(f"Missing or ambiguous distribution resource: {name}")
            images[name] = package.read(matches[0])
    if len(set(images.values())) != 2 or not all(img.startswith(b"\xff\xd8\xff") for img in images.values()):
        raise ValueError("Expected two distinct JPEG portraits")
    return images


def verify(apk: Path, artwork: Path, extract: bool = False) -> None:
    images = read_portraits(apk)
    directory = artwork / "drawable-nodpi"
    if extract:
        directory.mkdir(parents=True, exist_ok=False)
    for name, image in images.items():
        path = directory / (name + ".jpg")
        if extract:
            path.write_bytes(image)
        if image != path.read_bytes():
            raise ValueError(f"Incorrect distribution image: {name}")
    print("Verified both original author images and their resource assignments")


if __name__ == "__main__":
    extract = sys.argv[1] == "--extract"
    apk, directory = sys.argv[2:] if extract else sys.argv[1:]
    verify(Path(apk), Path(directory), extract)
