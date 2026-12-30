import sys, json, os
sys.path.insert(0, 'tools')
from concurrent.futures import ThreadPoolExecutor
import cv2, numpy as np, onnxruntime as ort, pipeline as p, urllib.request, time
def get(u, n=5):
    for i in range(n):
        try: return urllib.request.urlopen(urllib.request.Request(u, headers={'User-Agent': 'ci'}), timeout=90).read()
        except Exception:
            if i == n-1: raise
            time.sleep(3*(i+1))
HF='https://huggingface.co/tinylens/gender-classifier-small/resolve/3a1ad6c4823ac3f629ebbbbbf674019696491205/'
for f in ('config.json','preprocessor_config.json'):
    try: print(f, get(HF+f,1).decode())
    except Exception as e: print(f, e)
open('g.onnx','wb').write(get(HF+'onnx/model.onnx'))
S={'small':ort.InferenceSession('g.onnx')}
try:
    open('f.onnx','wb').write(get('https://github.com/yakhyo/fairface-onnx/releases/download/weights/fairface.onnx',2)); S['fairface']=ort.InferenceSession('f.onnx')
except Exception as e: print('fairface', e)
for k,s in S.items(): print(k,[(i.name,i.shape) for i in s.get_inputs()],[(o.name,o.shape) for o in s.get_outputs()])
fs=ort.InferenceSession(p.A+'face.onnx')
def load(cfg):
    rows=[]
    for off in range(0,600,100): rows+=json.loads(get(f'https://datasets-server.huggingface.co/rows?dataset=HuggingFaceM4%2FFairFace&config={cfg}&split=validation&offset={off}&length=100'))['rows']
    with ThreadPoolExecutor(16) as ex: ims=list(ex.map(lambda r: cv2.imdecode(np.frombuffer(get(r['row']['image']['src']),np.uint8),1), rows))
    return ims, np.array([r['row']['gender'] for r in rows]), rows[0]['row']['image']
M,D=p.MEAN,p.STD
def prob(name,s,crop,mode):
    x=crop.astype(np.float32)
    if 'bgr' not in mode: x=x[:,:,::-1]
    x = x/255 if 'raw' in mode else ((x/255-.5)/.5 if 'half' in mode else (x/255-M)/D)
    if 'px' in mode: x=x*0+crop[:,:,::-1].astype(np.float32)
    r=s.run(None,{s.get_inputs()[0].name:x.astype(np.float32).transpose(2,0,1)[None]})
    if name=='small': o=r[0][0]; return 1/(1+np.exp(o[1]-o[0]))
    o=r[[x.name for x in s.get_outputs()].index(next(x.name for x in s.get_outputs() if 'gender' in x.name.lower()))].reshape(-1)
    return 1/(1+np.exp(o[0]-o[1]))      # FairFace: 0 رجل، 1 امرأة
def rep(tag,q,g):
    q=np.array(q); w,m=q[g==1],q[g==0]
    print(f'{tag:44s} acc={((q>=.5)==(g==1)).mean():.3f} auc={np.mean(w[:,None]>m[None]):.3f} women@.5={(w>=.5).mean():.3f} men_wrong@.5={(m>=.5).mean():.3f} women@.35={(w>=.35).mean():.3f}/{(m>=.35).mean():.3f} women@.2={(w>=.2).mean():.3f}/{(m>=.2).mean():.3f}',flush=True)
A,ga,meta=load('0.25'); print('0.25 image', meta, A[0].shape, 'women', int((ga==1).sum()))
for n,s in S.items():
    for mode in ('rgb','bgr','half','raw','px'): rep(f'{n} dataset-crop {mode}',[prob(n,s,cv2.resize(i,(224,224)),mode) for i in A],ga)
B,gb,_=load('1.25')
bx=[max(p.faces(fs,i),key=lambda b:b[2]*b[3]) for i in B]
def crop(im,b,sc,pad=cv2.BORDER_CONSTANT,dy=0):
    x,y,w,h=b; side=sc*max(w,h); k=224/side; return cv2.warpAffine(im,np.float32([[k,0,112-(x+w/2)*k],[0,k,112-(y+h/2+dy*h)*k]]),(224,224),flags=cv2.INTER_LINEAR,borderMode=pad)
for n,s in S.items():
    for sc in (1.0,1.2,1.35,1.5,1.6,1.8,2.1): rep(f'{n} yunet x{sc}',[prob(n,s,crop(i,b,sc),'rgb') for i,b in zip(B,bx)],gb)
    rep(f'{n} yunet x1.35 up',[prob(n,s,crop(i,b,1.35,dy=-.1),'rgb') for i,b in zip(B,bx)],gb)
