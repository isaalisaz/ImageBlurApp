"""ينزّل نموذج التمييز، يقيس دقته على صور لم يتدرب عليها، ويصنع صورة الفحص."""
from concurrent.futures import ThreadPoolExecutor
import sys, json, hashlib, urllib.request, time, os
sys.path.insert(0, 'tools')
import cv2, numpy as np, onnxruntime as ort, pipeline as p
REV = '3a1ad6c4823ac3f629ebbbbbf674019696491205'
HF = f'https://huggingface.co/tinylens/gender-classifier-small/resolve/{REV}/'
def get(u, n=5):
    for i in range(n):
        try: return urllib.request.urlopen(urllib.request.Request(u, headers={'User-Agent': 'ci'}), timeout=60).read()
        except Exception as e:
            if i == n-1: raise
            time.sleep(4*(i+1))
m = get(HF+'onnx/model.onnx'); open(p.A+'gender.onnx', 'wb').write(m)
cfg = json.loads(get(HF+'config.json')); names = cfg.get('label_names') or cfg.get('pretrained_cfg', {}).get('label_names')
if not names: names = [v for _, v in sorted(cfg['id2label'].items(), key=lambda t: int(t[0]))]
names = [n.lower() for n in names]; assert sorted(names) == ['female', 'male'], cfg
open(p.A+'labels.txt', 'w').write(' '.join(names)); fi = names.index('female')
out = {'model_sha256': hashlib.sha256(m).hexdigest(), 'labels': names}
fs, gs = ort.InferenceSession(p.A+'face.onnx'), ort.InferenceSession(p.A+'gender.onnx')
rows = []
for off in range(0, 600, 100):
    u = f'https://datasets-server.huggingface.co/rows?dataset=HuggingFaceM4%2FFairFace&config=1.25&split=validation&offset={off}&length=100'
    rows += json.loads(get(u))['rows']
res, miss, pick = {0: [], 1: []}, 0, {0: [], 1: []}
with ThreadPoolExecutor(16) as ex: jpgs = list(ex.map(lambda r: get(r["row"]["image"]["src"]), rows))
for r, jpg in zip(rows, jpgs):
    r = r['row']; im = cv2.imdecode(np.frombuffer(jpg, np.uint8), 1); g = r['gender']   # 0 رجل، 1 امرأة
    f = p.faces(fs, im)
    if not f: miss += 1; continue
    b = max(f, key=lambda b: b[2]*b[3]); q = p.female(gs, fi, im, b); res[g].append(q)
    if len(f) == 1 and len(pick[g]) < 3 and (q > .95 if g else q < .05): pick[g].append(im)
w, mn = np.array(res[1]), np.array(res[0])
out['faces_not_found'] = f'{miss}/{len(rows)}'
for t in (.5, .35, .2): out[f'threshold_{t}'] = {'women_blurred': round(float((w >= t).mean()), 3), 'men_blurred_by_mistake': round(float((mn >= t).mean()), 3)}
out['n'] = {'women': len(w), 'men': len(mn)}
json.dump(out, open('out/model.json', 'w'), indent=1); print(out)
os.makedirs('app/src/debug/assets', exist_ok=True)
page = np.full((2400, 1080, 3), 235, np.uint8)
order = [pick[1][0], pick[0][0], pick[0][1], pick[1][1], pick[1][2], pick[0][2]]   # امرأة رجل / رجل امرأة / امرأة رجل
for i, im in enumerate(order):
    x, y = 40+520*(i % 2), 200+720*(i//2); page[y:y+480, x:x+480] = cv2.resize(im, (480, 480))
cv2.imwrite('app/src/debug/assets/montage.png', page)
