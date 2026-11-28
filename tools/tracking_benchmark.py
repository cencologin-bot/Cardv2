"""Mide latencia y coste por fotograma del seguimiento de cartas (escenas con cambios en los fotogramas 12, 24 y 36)."""
import time, sys, numpy as np, cv2
sys.path.insert(0, __import__("os").path.dirname(__import__("os").path.abspath(__file__)))
import reference_matcher as R
allc=[r+s for r in R.RANKS for s in R.SUITS]
def seq_scene(rng,codes,gh,noise=0,pulse=False,f=0,W=520,H=260):
    img=np.full((H,W),70,np.uint8)
    for k,c in enumerate(codes):
        t=cv2.cvtColor(cv2.imread(f"{R.CARDS}/{c}.png"),cv2.COLOR_BGR2GRAY)
        s=gh/R.REFERENCE_CROP_HEIGHT; r=cv2.resize(t,None,fx=s,fy=s,interpolation=cv2.INTER_AREA)
        x=20+k*(r.shape[1]+30); img[16:16+r.shape[0],x:x+r.shape[1]]=np.minimum(r,240)
    if pulse: img[200:240,400:500]=70+(f%2)*120
    if noise: img=np.clip(img+rng.normal(0,noise,img.shape),0,255).astype(np.uint8)
    return img
def run(seed,noise=0,pulse=False):
    rng=np.random.default_rng(seed); cs=list(rng.choice(allc,5,replace=False)); gh=int(rng.choice([30,44,70]))
    ev={0:cs[:3],12:cs[:4],24:[cs[0],cs[1],cs[4],cs[3]],36:cs[1:4]}
    m=R.Matcher(); cur=None; ts=[]; lat={}; ok=tot=0
    for f in range(48):
        if f in ev: cur=ev[f]; e=f
        g=seq_scene(rng,cur,gh,noise,pulse,f)
        t=time.time(); got={d["code"] for d in m.detect(g)}; ts.append((time.time()-t)*1000)
        if got==set(cur) and e not in lat: lat[e]=f-e
        if f%12>=3: tot+=1; ok+=(got==set(cur))
    return np.mean(ts),[lat.get(k,99) for k in (12,24,36)],ok,tot
for label,kw in (("estática sin ruido",{}),("con animación ajena",{"pulse":True}),("con ruido de vídeo σ=4",{"noise":4})):
    T=[];L=[];O=N=0
    for seed in range(4):
        t,l,ok,tot=run(seed,**kw); T.append(t);L+=l;O+=ok;N+=tot
    print(f"{label:<26}AHORA: {np.mean(T):5.0f} ms/frame | latencia al cambiar: media {np.mean(L):.1f} máx {max(L)} fotogramas | estable correcto {O}/{N}",flush=True)
