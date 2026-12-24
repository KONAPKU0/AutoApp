"""Compare the two bundled networks and a pinned, locally provided MobileNetV3.
Read private samples outside the source tree: a JSON list of {frames:[...], boxes:[[x,y,w,h],...]}.
Each row describes one page. Centres and sizes are pixels. Entire icons are held out
across time and perturbations. No screenshots, activations or labels are exported.
"""
import argparse
import hashlib
import json
from pathlib import Path
import struct
import cv2
import numpy as np
import train_icon as icons


def tiny(path, images):
    data = path.read_bytes()
    _, size, h, d = struct.unpack_from("<4s3I", data)
    f = np.frombuffer(data, dtype="<f4", offset=16)
    u, v, w, y = np.split(f, [size*h, (size+1)*h, (size+1)*h+h*d])
    weights = u.reshape(h, size).T, v, w.reshape(d, h).T, y
    rgb = np.stack([cv2.resize(a, (32, 32), interpolation=cv2.INTER_LINEAR) for a in images])
    return icons.run(icons.features(rgb), weights)[0]


def mobile(path, images, export=None):
    import onnx
    import onnxruntime as rt
    data = path.read_bytes()
    assert hashlib.sha256(data).hexdigest() == "d36eea8c3298d339c232581dff18beed6651eacd607d0a531b7bdb100f8dc713"
    model = onnx.load_from_string(data)
    # Globally pooled features before the classification head.
    model = onnx.utils.Extractor(onnx.shape_inference.infer_shapes(model)).extract_model(
        ["pixel_values"], ["/global_pool/pool/GlobalAveragePool_output_0"])
    data = model.SerializeToString()
    if export:
        Path(export).write_bytes(data)
    opt = rt.SessionOptions()
    opt.intra_op_num_threads = 3
    session = rt.InferenceSession(data, opt, providers=["CPUExecutionProvider"])
    def batch(rows):
        x = np.stack([cv2.resize(a, (128, 128)) for a in rows]).astype(np.float32)/255.
        x = (x - [.485, .456, .406]) / [.229, .224, .225]
        out = session.run(None, {"pixel_values": x.transpose(0, 3, 1, 2).astype(np.float32)})[0]
        out = out.reshape(len(rows), -1)
        return out/np.maximum(np.linalg.norm(out, axis=1, keepdims=True), 1e-6)
    return np.concatenate([batch(images[i:i+16]) for i in range(0, len(images), 16)])


def samples(manifest):
    inputs, split = [], []
    for page in json.loads(manifest.read_text(encoding="utf-8-sig")):
        if "templates" in page:
            for i, file in enumerate(page["templates"]):
                image = cv2.imread(str(manifest.parent / file))[:, :, ::-1]
                h, w = image.shape[:2]
                padded = cv2.copyMakeBorder(image, 5, 5, 5, 5, cv2.BORDER_REFLECT_101)
                split.append(i % 2)
                for dx, dy in [(0, 0), (0, 0), (2, -2), (-3, 2), (4, 3), (-4, -3)]:
                    a, b = 5 + dy, 5 + dx
                    inputs.append(padded[a:a+h, b:b+w])
            continue
        frames = [cv2.imread(str(manifest.parent / file))[:, :, ::-1] for file in page["frames"]]
        assert len(frames) >= 6
        for i, (x, y, w, h) in enumerate(page["boxes"]):
            split.append(i % 2)
            for t, (dx, dy) in enumerate([(0, 0), (0, 0), (2, -2), (-3, 2), (4, 3), (-4, -3)]):
                im = frames[t]
                row, col = y-h//2+dy, x-w//2+dx
                tile = im[row:row+h, col:col+w, :]
                assert tile.shape == (h, w, 3)
                inputs.append(tile)
    return inputs, np.array(split)


def scores(vectors, indices):
    rows = vectors.reshape(-1, 6, vectors.shape[-1])[indices]
    candidates = rows[:, 0, :]
    return rows[:, 1:, :] @ candidates.T


def fit(train):
    # Learn non-negative fusion weights from retrieval errors with projected gradient descent.
    w = np.full(train.shape[-1], 1/train.shape[-1])
    targets = np.eye(train.shape[0])[:, None, :]
    for _ in range(400):
        logits = (train @ w) * 20
        exp = np.exp(logits - logits.max(axis=2, keepdims=True))
        diff = exp/exp.sum(axis=2, keepdims=True) - targets
        grad = (diff[:, :, :, None] * train).sum(axis=2).mean(axis=(0, 1)) * 20
        w = np.maximum(.01, w - .04 * grad)
        w /= w.sum()
    return w


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("manifest", type=Path)
    parser.add_argument("model", type=Path)
    parser.add_argument("--export")
    args = parser.parse_args()
    patches, hold = samples(args.manifest)
    assert min(np.bincount(hold)) >= 4
    assets = Path("app/src/main/assets/visual")
    values = [tiny(assets/file, patches) for file in ("icon.bin", "search.bin")]
    values.append(mobile(args.model, patches, args.export))
    train, test = [np.stack([scores(v, hold == i) for v in values], axis=3) for i in range(2)]
    weights = fit(train)
    print("train", train.shape, "holdout", test.shape, "weights", weights)
    for name, s in zip(("48D", "96D", "MobileNetV3", "fusion"), [*np.moveaxis(test, 3, 0), test @ weights]):
        truth = np.arange(s.shape[0])[:, None]
        ok = s.argmax(axis=2) == truth
        print(name, "retrieved", ok.sum(), "/", ok.size, "unchanged position", ok[:, 0].sum(), "/", len(ok))


if __name__ == "__main__":
    main()
