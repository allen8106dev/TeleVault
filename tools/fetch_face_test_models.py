"""Fetch pinned, hash-checked OpenCV models for the opt-in JVM inference smoke test."""
import hashlib
from pathlib import Path
from urllib.request import urlopen

ROOT = Path(__file__).resolve().parents[1]
DEST = ROOT / "app/build/face-models"
COMMIT = "47534e27c9851bb1128ccc0102f1145e27f23f98"
MODELS = [
    ("face_detection_yunet", "face_detection_yunet_2023mar.onnx", 232589, "8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4"),
    ("face_recognition_sface", "face_recognition_sface_2021dec.onnx", 38696353, "0ba9fbfa01b5270c96627c4ef784da859931e02f04419c829e83484087c34e79"),
]
DEST.mkdir(parents=True, exist_ok=True)
for folder, name, size, expected in MODELS:
    target = DEST / name
    if target.exists() and hashlib.sha256(target.read_bytes()).hexdigest() == expected:
        continue
    url = f"https://media.githubusercontent.com/media/opencv/opencv_zoo/{COMMIT}/models/{folder}/{name}"
    with urlopen(url, timeout=60) as response:
        data = response.read(size + 1)
    assert len(data) == size and hashlib.sha256(data).hexdigest() == expected, "Model verification failed"
    target.write_bytes(data)
    print(f"Verified {name}: {size} bytes")
# License texts are packaged; models and test photos stay in ignored build output.
for folder, _, _, _ in MODELS:
    license_path = ROOT / "app/src/main/assets/people-licenses" / f"{folder}.txt"
    license_path.parent.mkdir(parents=True, exist_ok=True)
    with urlopen(f"https://raw.githubusercontent.com/opencv/opencv_zoo/{COMMIT}/models/{folder}/LICENSE", timeout=30) as response:
        license_path.write_bytes(response.read())
with urlopen("https://raw.githubusercontent.com/microsoft/onnxruntime/v1.23.2/LICENSE", timeout=30) as response:
    (ROOT / "app/src/main/assets/people-licenses/onnxruntime.txt").write_bytes(response.read())
# An upstream sample, for local test execution only; it is not packaged or committed.
with urlopen("https://raw.githubusercontent.com/opencv/opencv/4.10.0/samples/data/lena.jpg", timeout=30) as response:
    (DEST / "sample.jpg").write_bytes(response.read())
print("Local inference fixtures ready (app/build/face-models).")
