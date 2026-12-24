"""Check the public distribution's asset boundary before committing or publishing."""
import hashlib
from pathlib import Path
import re
import subprocess
import sys
import zipfile

ROOT = Path(__file__).resolve().parents[1]
ASSETS = "app/src/main/assets/"
OCR = {"det.onnx", "rec.onnx", "keys.txt", "NOTICE.txt", "LICENSE-PaddleOCR", "LICENSE-MaaCommonAssets"}
PRIVATE = re.compile(
    r"(^|/)(local\.properties|.*(?:secret|keystore|signing).*\.properties|\.env(?:\..*)?|"
    r"[^/]+\.(?:apk|aab|jks|p12|pfx|key|pem|zip|log|db|png|jpg|jpeg|webp|mp4|hprof))$",
    re.I,
)


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def verify_assets(names, read):
    require(set(names) == {"ocr/" + name for name in OCR} | {"visual/icon.bin", "visual/search.bin", "visual/mobile.onnx"}, "Unexpected or missing assets")
    require(hashlib.sha256(read("visual/mobile.onnx")).hexdigest() ==
            "f677422d3e36bb0a59c2234cbfb11808d48650276ed7fd275d3ad29fee19732e",
            "Check MobileNetV3 feature backbone")
    require(hashlib.sha256(read("visual/search.bin")).hexdigest() ==
            "e1875f9b7402a9a6caaef35b9e90cd4e4868af8a7e30b26b5830247c0f02338d",
            "Check synthetic retrieval model and training script")
    require(hashlib.sha256(read("visual/icon.bin")).hexdigest() ==
            "1cc8ce4c70b91438e2ec5280724c2e6c70bf66756cc4c575ed82bad630e560f7",
            "Check synthetic icon model and training script")
    hashes = re.findall(r"^([a-f0-9]{64})  (.+)$", read("ocr/NOTICE.txt").decode().replace("\r", ""), re.M)
    require({name for _, name in hashes} == {"det.onnx", "rec.onnx", "keys.txt"}, "Check OCR manifest")
    for digest, name in hashes:
        require(hashlib.sha256(read("ocr/" + name)).hexdigest() == digest, f"Bad digest for {name}")


def check_checkout():
    tracked = subprocess.check_output(["git", "ls-files", "-z"], cwd=ROOT).decode().split("\0")
    for name in tracked:
        require(not PRIVATE.search(name), "Private configuration, capture or generated file is tracked")
        require("/assets/" not in name or name.startswith(ASSETS), "Unexpected source set assets")
    wrapper = ROOT / "gradle/wrapper/gradle-wrapper.jar"
    require(hashlib.sha256(wrapper.read_bytes()).hexdigest() ==
            "81a82aaea5abcc8ff68b3dfcb58b3c3c429378efd98e7433460610fecd7ae45f",
            "Verify wrapper against Gradle 8.13 before changing this digest")
    verify_assets([n[len(ASSETS):] for n in tracked if n.startswith(ASSETS)],
                  lambda n: (ROOT / ASSETS / n).read_bytes())


def check_apk(path):
    with zipfile.ZipFile(path) as apk:
        assets = [name[7:] for name in apk.namelist() if name.startswith("assets/") and not name.endswith("/")]
        verify_assets([n for n in assets if n not in {"dexopt/baseline.prof", "dexopt/baseline.profm"}],
                      lambda n: apk.read("assets/" + n))


if __name__ == "__main__":
    check_checkout()
    for file in sys.argv[1:]:
        check_apk(file)
    print("Public distribution checks passed")
