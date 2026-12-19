#!/usr/bin/env python3
"""Check install identity, signing continuity and dynamically loaded assets after shrinking."""
import argparse
import hashlib
import re
import subprocess
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
OUTPUTS = ROOT / "app/build/outputs"
# Public certificate fingerprint only. This pins the v1.3.0 pre-release line.
CERTIFICATE = "e2b4c47f385e41c26f8863f76937f00e7553fa31de22c5aaa6e57649f9deaed9"


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def command(*args):
    return subprocess.check_output(args, text=True)


def verify(variant, certificate):
    apk = OUTPUTS / "apk" / variant / f"app-{variant}.apk"
    require(apk.is_file(), f"Missing {apk}. Build assemble{variant.title()} first.")
    signed = command("apksigner", "verify", "--print-certs", apk)
    signers = re.findall(r"Signer #\d+ certificate SHA-256 digest: (\w+)", signed)
    require(signers == [certificate], f"{apk.name} has a different signer. Check your keystore.")

    expected = "com.headphonealarm" + (".preview" if variant == "preview" else "")
    badging = command("aapt2", "dump", "badging", apk)
    require(f"package: name='{expected}'" in badging, f"Unexpected package in {apk.name}")
    require("application-debuggable" not in badging, f"{apk.name} is debuggable")
    version = re.search(r"versionCode='(\d+)'", badging)
    require(version, f"No version code in {apk.name}")

    # Resource paths can be renamed by AAPT. Follow the table just as saved tone URIs do.
    resources = command("aapt2", "dump", "resources", apk)
    with zipfile.ZipFile(apk) as archive:
        for tone in (ROOT / "app/src/main/res/raw").glob("tone_*.wav"):
            entry = re.search(rf"raw/{re.escape(tone.stem)}\s+.*?\(file\) (\S+)", resources, re.S)
            require(entry and archive.read(entry[1]) == tone.read_bytes(), f"Invalid tone {tone.name}")

    # Shizuku resolves these services by name from another process.
    mapping = OUTPUTS / "mapping" / variant / "mapping.txt"
    names = {f"com.headphonealarm.keepalive.{cls}" for cls in ("AlarmWatchdog", "BatteryExemptionService")}
    with mapping.open(encoding="utf-8") as lines:
        for line in lines:
            name = line.partition(" -> ")[0]
            if name in names and line.rstrip() == f"{name} -> {name}:":
                names.remove(name)
                if not names:
                    break
    require(not names, f"Missing or renamed Shizuku service: {names}")
    print(f"{hashlib.sha256(apk.read_bytes()).hexdigest()}  {apk.name}")
    return version[1]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--certificate", default=CERTIFICATE, help="Expected signer SHA-256 in hex")
    args = parser.parse_args()
    expected = args.certificate.replace(":", "").lower()
    normal = verify("release", expected)
    preview = verify("preview", expected)
    require(normal == preview, "Different version codes in release and preview.")


if __name__ == "__main__":
    main()
