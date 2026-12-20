"""Check all three offline images in a packaged Android app."""
import os
from pathlib import Path
import re
import subprocess
import sys
from zipfile import ZipFile

FILES = ("ic_sunaro_author_avatar.jpg", "ic_dshgo_author_avatar.jpg", "ic_dshgo_logo.png", "ic_dshgo_detail_logo.png")
RES = Path(__file__).resolve().parents[1] / "app/src/main/res/drawable-nodpi"


def verify(apk: Path) -> None:
    exe = "aapt2.exe" if os.name == "nt" else "aapt2"
    tool = Path(os.environ["ANDROID_HOME"]) / "build-tools" / "36.0.0" / exe
    resources = subprocess.check_output([tool, "dump", "resources", apk], encoding="utf-8", errors="replace")
    seen = set()
    with ZipFile(apk) as package:
        for filename in FILES:
            path = RES / filename
            name = re.escape(path.stem)
            matches = re.findall(rf"drawable/{name}\s+\(nodpi\) \(file\) (res/[a-zA-Z0-9_./-]+{re.escape(path.suffix)})", resources)
            if len(matches) != 1:
                raise ValueError(f"Missing or ambiguous resource: {filename}")
            image = package.read(matches[0])
            if image in seen or image != path.read_bytes():
                raise ValueError(f"Incorrect image: {filename}")
            seen.add(image)
    print("Verified both offline portraits and both bundled DSH-GO icons")


if __name__ == "__main__":
    verify(Path(sys.argv[1]))
