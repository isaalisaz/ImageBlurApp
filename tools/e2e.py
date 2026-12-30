"""يشغّل التطبيق على محاكي ويتأكد أن صور النساء تشوّشت وصور الرجال بقيت واضحة."""
import subprocess, time, json, sys, re, os
sys.path.insert(0, 'tools')
import cv2, numpy as np
api = sys.argv[1]; PK = 'com.imageblur.app.debug'; o = {'api': api}
def sh(*a): return subprocess.run(['adb', *a], capture_output=True, timeout=120).stdout
def shot(): return cv2.imdecode(np.frombuffer(sh('exec-out', 'screencap', '-p'), np.uint8), 1)
def show(**k):
    sh('shell', 'am', 'force-stop', PK) if k.pop('stop', False) else None
    sh('shell', 'am', 'start', '-W', *(['-f', '0x10008000'] if k.pop('fresh', False) else []), '-n', f'{PK}/com.imageblur.app.TestActivity', *sum((['--ez', a, str(v).lower()] for a, v in k.items()), []))
def cells(im):
    H, W = im.shape[:2]; r = []
    for i in range(6):
        x, y = 40+520*(i % 2), 200+720*(i//2)
        c = im[int((y+140)*H/2400):int((y+390)*H/2400), int((x+100)*W/1080):int((x+380)*W/1080)]
        r.append(cv2.Laplacian(cv2.cvtColor(c, cv2.COLOR_BGR2GRAY), cv2.CV_64F).var())
    return np.array(r)
sh('install', '-r', 'app/build/outputs/apk/debug/app-debug.apk')
for s in ('window_animation_scale', 'transition_animation_scale', 'animator_duration_scale'): sh('shell', 'settings', 'put', 'global', s, '0')
show(); time.sleep(6); base = cells(shot())
sh('shell', 'settings', 'put', 'secure', 'enabled_accessibility_services', f'{PK}/com.imageblur.app.BlurService')
sh('shell', 'settings', 'put', 'secure', 'accessibility_enabled', '1'); time.sleep(20)
ratios = []
for _ in range(12): im = shot(); ratios.append(cells(im)/base); time.sleep(.7)
R = np.array(ratios); women = [0, 3, 4]; men = [1, 2, 5]
o['sharpness_left_women'] = R[:, women].max(0).round(3).tolist(); o['sharpness_left_men'] = R[:, men].min(0).round(3).tolist()
o['frames_all_women_blurred'] = f'{int((R[:, women] < .35).all(1).sum())}/12'
H, W = im.shape[:2]
show(fresh=True, body=True); time.sleep(18); o['body_mode_women'] = (cells(shot())/base)[women].round(3).tolist()
show(fresh=True, allow=False); time.sleep(10); off = cells(shot())/base; o['service_alive'] = b'BlurService' in sh('shell', 'settings', 'get', 'secure', 'enabled_accessibility_services'); o['other_app_untouched'] = off.round(3).tolist()
if api != '33':
    import onnxruntime as ort, pipeline as p
    fs, gs = ort.InferenceSession(p.A+'face.onnx'), ort.InferenceSession(p.A+'gender.onnx'); seen = {'women': 0, 'men': 0}; frames = 0; steps = []
    show(fresh=True, feed=True); time.sleep(20)
    def count(im): return [p.female(gs, 1, im, b) >= .5 for b in p.faces(fs, im)]
    s0 = count(shot()); o['feed_still'] = {'women_visible': sum(s0), 'men_visible': len(s0)-sum(s0)}
    for d in range(5):      # سحب بطيء مع لقطات أثناء الحركة
        a, b = (1700, 1100) if d % 2 == 0 else (1100, 1700)
        j = subprocess.Popen(['adb', 'shell', 'input', 'swipe', '500', str(a), '500', str(b), '2500']); time.sleep(.3)
        ims = []
        while j.poll() is None: ims.append(shot())
        time.sleep(8)
        for im in ims: c = count(im); frames += 1; seen['women'] += sum(c); seen['men'] += len(c)-sum(c)
    o['feed_moving'] = {'frames': frames, 'women_visible': seen['women'], 'men_visible': seen['men']}
sh('shell', 'input', 'keyevent', 'HOME'); time.sleep(4)
sh('shell', 'am', 'start', '-n', f'{PK}/com.imageblur.app.MainActivity'); time.sleep(4); cv2.imwrite(f'out/ui_{api}.png', shot())
log = sh('logcat', '-d', '-s', 'BlurSvc:V', 'AndroidRuntime:E').decode(errors='replace')
ms = [int(x) for x in re.findall(r' ms=(\d+)', log)]; q = [int(x) for x in re.findall(r' quick=(\d+)', log)]; o['quick_ms_median'] = float(np.median(q)) if q else None; o['analyse_ms_median'] = float(np.median(ms)) if ms else None
o['last_blurred_after_leaving'] = (re.findall(r'blurred=(\d+)', log) or [None])[-1]; o['crash'] = 'FATAL' in log
o['ok'] = bool((R[:, women] < .35).all(1).mean() >= .9 and (R[:, men] > .7).all() and max(o['body_mode_women']) < .35 and (off > .95).all() and o['service_alive'] and not o['crash'])
open(f'out/log_{api}.txt', 'w').write(log[-14000:]); json.dump(o, open(f'out/e2e_{api}.json', 'w'), indent=1); print(o)
sys.exit(0 if o['ok'] else 1)
