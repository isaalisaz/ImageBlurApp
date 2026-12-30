"""نفس خطوات Detector.java، لقياس الدقة قبل البناء."""
import cv2, numpy as np, onnxruntime as ort
A = 'app/src/main/assets/'
MEAN, STD = np.array([.485, .456, .406], np.float32), np.array([.229, .224, .225], np.float32)

def faces(sess, bgr, long=832, thr=.6):
    H, W = bgr.shape[:2]; k = min(1, long / max(H, W)); w, h = round(W*k), round(H*k)
    pw, ph = (w+31)//32*32, (h+31)//32*32
    x = np.zeros((ph, pw, 3), np.float32); x[:h, :w] = cv2.resize(bgr, (w, h))
    names = [o.name for o in sess.get_outputs()]
    r = dict(zip(names, sess.run(None, {'input': x.transpose(2, 0, 1)[None]}))); c = []
    for s in (8, 16, 32):
        sc = np.sqrt(np.clip(r[f'cls_{s}'][0, :, 0], 0, 1) * np.clip(r[f'obj_{s}'][0, :, 0], 0, 1)); b = r[f'bbox_{s}'][0]; cols = pw//s
        for i in np.where(sc >= thr)[0]:
            cx, cy = (i % cols + b[i, 0])*s, (i//cols + b[i, 1])*s; bw, bh = np.exp(b[i, 2:])*s
            c.append((sc[i], (cx-bw/2)/k, (cy-bh/2)/k, bw/k, bh/k))
    if not c: return []
    c = np.array(c); keep = cv2.dnn.NMSBoxes(c[:, 1:].tolist(), c[:, 0].tolist(), thr, .3)
    return [c[i, 1:] for i in np.array(keep).flatten()]

def female(sess, idx, bgr, b, scale=1.0):
    x, y, w, h = b; side = scale*max(w, h); g = 224; k = g/side
    M = np.float32([[k, 0, g/2-(x+w/2)*k], [0, k, g/2-(y+h/2)*k]])
    c = cv2.cvtColor(cv2.warpAffine(bgr, M, (g, g), flags=cv2.INTER_LINEAR), cv2.COLOR_BGR2RGB).astype(np.float32)/255
    o = sess.run(['gender_output'], {sess.get_inputs()[0].name: ((c-MEAN)/STD).transpose(2, 0, 1)[None]})[0][0]
    return float(1/(1+np.exp(o[1-idx]-o[idx])))
