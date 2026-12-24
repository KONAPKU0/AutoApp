"""Train the small icon encoder on generated shapes. No game or personal data.

Run from the repository root with CPython 3.13, NumPy 2.3.3 and OpenCV 4.13.0.
Use --evaluate to score existing weights. All data and batches have fixed seeds.
"""
import os
os.environ["OPENBLAS_NUM_THREADS"] = "1"
os.environ["OMP_NUM_THREADS"] = "1"

import argparse
from pathlib import Path
import struct
import time
import cv2
import numpy as np

cv2.setNumThreads(1)
cv2.setUseOptimized(False)
OUTPUT = Path("app/src/main/assets/visual/icon.bin")
DIMS = (252, 96, 48)
HEADER = struct.pack("<4s3I", b"ICN1", *DIMS)


def color(rng, low=0, high=256):
    return tuple(map(int, rng.integers(low, high, size=3)))


def backgrounds(rng):
    # Independent textures, gradients, ribbons, particles, and flat scenes.
    bank = []
    for _ in range(320):
        side = int(rng.choice([1, 2, 5, 9]))
        image = cv2.resize(rng.integers(4, 212, (side, side, 3), dtype=np.uint8), (64,64))
        for _ in range(rng.integers(1, 8)):
            x,y = map(int, rng.integers(0, 64, 2))
            cv2.circle(image, (x,y), int(rng.integers(1, 26)), color(rng), -1, cv2.LINE_AA)
        bank.append(image)
    return bank


def glyph(rng, kind, ink, plate):
    image = plate.copy()
    r = int(rng.integers(11, 18))
    if kind == 0:
        cv2.circle(image, (32,32), r, ink, int(rng.integers(3,8)), cv2.LINE_AA)
    elif kind == 1:
        cv2.line(image, (32-r,32), (32+r,32), ink, 6, cv2.LINE_AA)
        cv2.line(image, (32,32-r), (32,32+r), ink, 6, cv2.LINE_AA)
    elif kind == 2:
        pts = rng.integers(14, 51, (6,2), dtype=np.int32)
        cv2.polylines(image, [pts], False, ink, 4, cv2.LINE_AA)
    elif kind == 3:
        label = "AENHT1478"[rng.integers(9)]
        cv2.putText(image, label, (20,45), cv2.FONT_HERSHEY_SIMPLEX, 1.28, ink, 4, cv2.LINE_AA)
    else:
        sides = kind - 1
        theta = np.arange(2*sides)*np.pi/sides - np.pi/2
        radius = np.tile([r+3, r*(.44 if sides > 4 else .86)], sides)
        pts = (32 + np.stack((np.cos(theta),np.sin(theta)), axis=1)*radius[:,None]).astype(np.int32)
        cv2.fillPoly(image, [pts], ink, cv2.LINE_AA)
    return image


def family(rng):
    """Same plate with different glyphs, and inactive variants of both."""
    shape = int(rng.integers(0, 5))
    ink, fill = color(rng,155), color(rng,12,141)
    plate = np.zeros((64,64,4),dtype=np.uint8)
    if shape != 0:
        radius = int(rng.integers(19,29))
        for r, rgb in [(radius,color(rng, 90)),(radius - int(rng.integers(1,5)),fill)]:
            if shape in (1,2):
                cv2.circle(plate,(32,32),r,(*rgb,255),-1,cv2.LINE_AA)
            else:
                cv2.rectangle(plate,(32-r,32-r),(32+r,32+r),(*rgb,255),-1,cv2.LINE_AA)
    a,b = rng.choice(9,2,replace=False)
    images = [glyph(rng,kind,(*ink,255),plate) for kind in (a,b)]
    grey = []
    for image in images:
        disabled = image.copy()
        disabled[:,:,:3] = (cv2.cvtColor(image,cv2.COLOR_RGBA2GRAY)[:,:,None] * .61).astype(np.uint8)
        grey.append(disabled)
    return images + grey


def batch(rng, bg):
    icons = np.stack([icon for _ in range(16) for icon in family(rng)])
    # Two independently shifted and rendered views of each sprite.
    samples = []
    for i in range(128):
        sprite = icons[i%64]
        layer = bg[rng.integers(len(bg))]
        dx,dy = map(int, rng.integers(-2,3,2))
        opacity = sprite[:,:,3,None].astype(np.float32) / 255
        brightness = float(rng.uniform(*BRIGHTNESS))
        composed = np.minimum(255,sprite[:,:,:3]*brightness + layer*(1-opacity))
        composed = np.roll(composed,(dy,dx),axis=(0,1))
        samples.append(cv2.resize(composed.astype(np.uint8),(32,32),interpolation=cv2.INTER_AREA))
    return features(np.stack(samples))


def features(image):
    # RGB plus 4 unsigned orientation bins, pooled over 6x6 cells.
    rgb = image.astype(np.int32)
    lum = ((77*rgb[:,:,:,0]+150*rgb[:,:,:,1]+29*rgb[:,:,:,2]) >> 8)
    dx = lum[:,1:-1,2:] - lum[:,1:-1,:-2]
    dy = lum[:,2:,1:-1] - lum[:,:-2,1:-1]
    d = np.minimum(abs(dx),abs(dy))
    diag = np.where((dx*dy >= 0),d,0)
    raw = np.concatenate((rgb[:,1:-1,1:-1], np.stack((abs(dx)-d,abs(dy)-d,diag,d-diag),axis=-1)),axis=-1)
    pooled = raw.reshape(-1,6,5,6,5,7).sum(axis=(2,4)).astype(np.float32)
    pooled[:,:,:,:3] = pooled[:,:,:,:3]/(127.5*25) - 1
    pooled[:,:,:,3:] = np.sqrt(pooled[:,:,:,3:]/500)
    return pooled.reshape(-1,DIMS[0])


def run(x, weights):
    w,b,v,c = weights
    hidden = np.maximum(x@w + b,0)
    encoded = hidden@v + c
    norm = np.maximum(1e-6,np.linalg.norm(encoded,axis=1,keepdims=True))
    return encoded/norm, hidden, norm


def gradients(x, weights):
    # Symmetric InfoNCE. Other glyphs, including the inactive state, are negatives.
    vec,h,norm = run(x,weights)
    temp = .085
    logits = (vec[:64]@vec[64:].T) / temp
    scores = np.exp(logits-logits.max())
    p = scores/scores.sum(axis=1,keepdims=True)
    q = scores/scores.sum(axis=0,keepdims=True)
    loss = -.5*(np.log(p.diagonal()).mean()+np.log(q.diagonal()).mean())
    d = (p+q-2*np.eye(64,dtype=np.float32))/(128*temp)
    dv = np.concatenate([d@vec[64:],d.T@vec[:64]])
    dy = (dv - (vec*dv).sum(axis=1,keepdims=True)*vec)/norm
    dh = (dy@weights[2].T)*(h>0)
    return loss, (x.T@dh,dh.sum(axis=0),h.T@dy,dy.sum(axis=0))


def train(steps):
    rng = np.random.default_rng(210)
    bg = backgrounds(rng)
    weights = []
    for a,b in zip(DIMS,DIMS[1:]):
        weights += [rng.normal(0,(1/a)**.5,(a,b)).astype(np.float32), np.zeros(b,dtype=np.float32)]
    m = list(map(np.zeros_like,weights))
    v = list(map(np.zeros_like,weights))
    start = time.perf_counter()
    for step in range(1,steps+1):
        loss, grads = gradients(batch(rng,bg),weights)
        lr = RATE * (1-.9 * (step-1)/steps)
        for i, grad in enumerate(grads):
            m[i] = .9*m[i] + .1*grad
            v[i] = .999*v[i] + .001*grad**2
            weights[i] -= lr*(m[i]/(1-.9**step))/(np.sqrt(v[i]/(1-.999**step)) + 1e-8)
        if step%100 == 0:
            print(f"{step:4} batches, loss {loss:.3f}, {time.perf_counter()-start:.1f}s",flush=True)
    return weights


def evaluate(weights, seed=211):
    rng = np.random.default_rng(seed)
    bg = backgrounds(rng)
    sims = []
    for _ in range(40):
        vec,_,_ = run(batch(rng,bg),weights)
        sims.append(vec[:64]@vec[64:].T)
    sims = np.stack(sims)
    idx = np.arange(64)
    chosen = sims.argmax(axis=2)
    print("1 of 64 same sprite retrieval", (chosen == idx).sum(), "/", chosen.size)
    for label, shift in [("positive",0),("other symbol",1),("other state",2),("unrelated",4)]:
        scores = sims[:,idx,idx ^ shift]
        print(label, np.round(np.percentile(scores,[1,5,25,50,75,95,99]),3))
    # Query one sprite against a positive and the other symbol on its plate.
    # Repeat with the labels swapped to measure detection of known negatives.
    same,other = sims[:,idx,idx],sims[:,idx,idx^1]
    print("known negative veto", ((same>=.85)&(same-other>=.12)).sum(), "/", chosen.size)
    print("false veto", ((other>=.85)&(other-same>=.12)).sum(), "/", chosen.size)
    return sims


BRIGHTNESS = (.93,1.04)
RATE = .0015


def main():
    global OUTPUT, DIMS, HEADER, BRIGHTNESS, RATE
    cli = argparse.ArgumentParser()
    cli.add_argument("--evaluate",action="store_true")
    cli.add_argument("--steps", type=int)
    cli.add_argument("--search", action="store_true", help="96D retrieval weights instead of the 48D veto network")
    cli.add_argument("--seed", type=int, default=211, help="generated evaluation set seed")
    args = cli.parse_args()
    if args.search:
        OUTPUT = OUTPUT.with_name("search.bin")
        DIMS = (252, 256, 96)
        HEADER = struct.pack("<4s3I", b"ICN2", *DIMS)
        RATE = .0012
    args.steps = args.steps or (4200 if args.search else 1200)
    if not args.evaluate:
        if args.search:
            BRIGHTNESS = (.90,1.07)
        weights = train(args.steps)
        OUTPUT.parent.mkdir(exist_ok=True,parents=True)
        # Inference reads each neuron's inputs contiguously.
        OUTPUT.write_bytes(HEADER + b"".join(w.T.astype("<f4").tobytes() for w in weights))
    BRIGHTNESS = (.93,1.04)  # Identical evaluation distribution for either network
    data = OUTPUT.read_bytes()
    assert data[:len(HEADER)] == HEADER
    raw = np.frombuffer(data,dtype="<f4",offset=len(HEADER))
    a,b,c = DIMS
    u,v,w,y = np.split(raw,[a*b,(a+1)*b,(a+1)*b+b*c])
    evaluate((u.reshape(b,a).T,v,w.reshape(c,b).T,y),args.seed)


if __name__=="__main__":
    main()
