"""Install the pinned, checksum-verified Gradle and seed the standard Wrapper cache."""
import argparse
import hashlib
import os
from pathlib import Path
import shutil
import urllib.request
import zipfile

VERSION = "9.3.1"
URL = f"https://services.gradle.org/distributions/gradle-{VERSION}-bin.zip"
SHA256 = "b266d5ff6b90eada6dc3b20cb090e3731302e553a27c5d3e4df1f0d76beaff06"


def bootstrap(root: Path, archive: Path | None = None) -> None:
    tools = root.parent / "work" / "tools"
    tools.mkdir(parents=True, exist_ok=True)
    archive = archive or tools / f"gradle-{VERSION}-bin.zip"
    if not archive.exists():
        partial = archive.with_suffix(".zip.part")
        print(f"Downloading Gradle {VERSION} from the official distribution service...")
        with urllib.request.urlopen(URL, timeout=30) as source, partial.open("wb") as target:
            shutil.copyfileobj(source, target, length=1024 * 1024)
        partial.replace(archive)
    with archive.open("rb") as source:
        digest = hashlib.file_digest(source, "sha256").hexdigest()
    if digest != SHA256:
        raise ValueError("Gradle SHA-256 mismatch; no files were installed")
    distribution = tools / f"gradle-{VERSION}"
    if not (distribution / "bin" / "gradle.bat").exists():
        with zipfile.ZipFile(archive) as source:
            source.extractall(tools)
    # Gradle PathAssembler uses the positive MD5 URL digest encoded in base 36.
    value = int.from_bytes(hashlib.md5(URL.encode()).digest(), "big")
    alphabet = "0123456789abcdefghijklmnopqrstuvwxyz"
    key = ""
    while value:
        value, remainder = divmod(value, 36)
        key = alphabet[remainder] + key
    home = Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle"))
    cache = home / "wrapper" / "dists" / f"gradle-{VERSION}-bin" / key
    cache.mkdir(parents=True, exist_ok=True)
    cached = cache / f"gradle-{VERSION}-bin.zip"
    if not cached.exists() and not cached.with_suffix(".zip.ok").exists():
        shutil.copyfile(archive, cached)
    print(f"Gradle {VERSION} verified; local tools and Wrapper cache are ready.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[1])
    parser.add_argument("--zip", type=Path)
    args = parser.parse_args()
    bootstrap(args.root.resolve(), args.zip.resolve() if args.zip else None)
