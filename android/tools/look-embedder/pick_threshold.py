import sys, glob, os, random, numpy as np, io
from PIL import Image, ImageEnhance
from ai_edge_litert.interpreter import Interpreter
random.seed(0); MODE='stdnorm'  # brightness and contrast evened out, as LookEmbedder.normalize
it = Interpreter(model_path=sys.argv[1]); it.allocate_tensors()
inp = it.get_input_details()[0]["index"]; out = it.get_output_details()[0]["index"]
def emb(img):
    from area import area_resize
    x = area_resize(np.asarray(img.convert("RGB"), dtype=np.float32)/255.).astype(np.float32)
    m = x.mean(); s = x.std()
    x = np.clip(x*(0.45/max(m,0.02)) if MODE=='gain' else (x-m)/max(s,0.02)*0.22+0.45, 0, 1).transpose(2,0,1)[None]
    it.set_tensor(inp, x); it.invoke(); return it.get_tensor(out)[0].copy()
def color(img, g=4):
    a = np.asarray(img.convert("RGB"), dtype=np.float32)/255.; h,w,_ = a.shape
    return np.array([a[y*h//g:(y+1)*h//g, x*w//g:(x+1)*w//g].reshape(-1,3).mean(0) for y in range(g) for x in range(g)]).ravel()
def cd(a,b): return float(np.abs(a-b).mean())
def ed(a,b): return float(1-np.dot(a,b))
files = sorted(glob.glob(sys.argv[2]+"/*.png"))
files = [f for f in files if min(Image.open(f).size) >= 48]
random.shuffle(files); files = files[:220]
imgs = {f: Image.open(f).convert("RGB") for f in files}
def augs(im):
    w,h = im.size; out=[]
    for b in (0.65, 1.4): out.append(("bright%.2f"%b, ImageEnhance.Brightness(im).enhance(b)))
    out.append(("contrast", ImageEnhance.Contrast(im).enhance(0.7)))
    r,g,bb = im.split(); out.append(("warm", Image.merge("RGB",(r.point(lambda v:min(255,int(v*1.12))),g,bb.point(lambda v:int(v*0.88))))))
    dx,dy = int(w*0.08), int(h*0.08); out.append(("shift", im.crop((dx,dy,w,h)).resize((w,h))))
    out.append(("zoom", im.crop((int(w*.06),int(h*.06),int(w*.94),int(h*.94)))))
    buf=io.BytesIO(); im.resize((max(8,w//2),max(8,h//2))).save(buf,"JPEG",quality=55); out.append(("lowres", Image.open(io.BytesIO(buf.getvalue())).convert("RGB")))
    return out
E = {f: emb(im) for f,im in imgs.items()}; C = {f: color(im) for f,im in imgs.items()}
same_e=[]; same_c=[]; worst=[]
for f,im in imgs.items():
    for n,a in augs(im):
        d=ed(E[f],emb(a)); same_e.append(d); same_c.append(cd(C[f],color(a))); worst.append((d,n))
diff_e=[]; look_e=[]; same_photo_e=[]
fl=list(imgs)
for i in range(len(fl)):
    for j in range(i+1,len(fl)):
        d=ed(E[fl[i]],E[fl[j]]); diff_e.append(d)
        if cd(C[fl[i]],C[fl[j]])<=0.12: look_e.append(d)
        if os.path.basename(fl[i]).split("_")[0]==os.path.basename(fl[j]).split("_")[0]: same_photo_e.append(d)
same_e=np.array(same_e); diff_e=np.array(diff_e); look_e=np.array(look_e); same_c=np.array(same_c)
print("crops",len(fl),"same pairs",len(same_e),"diff pairs",len(diff_e),"look-alike diff pairs",len(look_e),"same-photo diff",len(same_photo_e))
print("colour look on SAME thing (augmented): fails (>0.12) %.1f%%"%(100*(same_c>0.12).mean()))
for q in (50,90,95,98,99): print(" same-thing embed dist p%d=%.3f"%(q,np.percentile(same_e,q)))
for q in (1,2,5,10): print(" look-alike diff embed dist p%d=%.3f  | all diff p%d=%.3f | same-photo diff p%d=%.3f"%(q,np.percentile(look_e,q),q,np.percentile(diff_e,q),q,np.percentile(same_photo_e,q)))
for T in (0.15,0.20,0.25,0.30,0.35):
    print("T=%.2f  same kept %.1f%%  look-alike wrongly same %.2f%%  same-photo wrongly same %.2f%%"%(T,100*(same_e<=T).mean(),100*(look_e<=T).mean(),100*(np.array(same_photo_e)<=T).mean()))
from collections import defaultdict
by=defaultdict(list)
for d,n in worst: by[n].append(d)
print({n: round(float(np.percentile(v,95)),3) for n,v in by.items()})
