"""Render offline FC and SFC library thumbnails using desktop libretro cores."""
import ctypes as C
import json
import multiprocessing as mp
import os
from pathlib import Path
import zipfile
from PIL import Image, ImageStat

ROOT=Path(__file__).resolve().parents[1]
OUT=ROOT/"build/cart-images"
ROM=Path("D:/game/模拟器")
PTR=C.c_void_p
class Game(C.Structure):
    _fields_=[("path",C.c_char_p),("data",PTR),("size",C.c_size_t),("meta",C.c_char_p)]

class Capture:
    def __init__(self,name):
        self.lib=C.CDLL(str(ROOT/"build/thumbnail-tools"/(name+"_libretro.dll")))
        self.callbacks=[]
        self.format=0
        def register(name,result,args,fn):
            cb=C.CFUNCTYPE(result,*args)(fn)
            self.callbacks.append(cb)
            getattr(self.lib,"retro_set_"+name)(cb)
        def env(cmd,p):
            if cmd==10:self.format=C.cast(p,C.POINTER(C.c_int))[0];return True
            if cmd==3:C.cast(p,C.POINTER(C.c_bool))[0]=True;return True
            if cmd==65587:return True
            return False
        def video(p,w,h,pitch):
            if self.want and p and w and h:
                mode=("BGR;15","BGRX","BGR;16")[self.format]
                self.frame=Image.frombytes("RGB",(w,h),C.string_at(p,pitch*h),"raw",mode,pitch,1)
        register("environment",C.c_bool,[C.c_uint,PTR],env)
        register("video_refresh",None,[PTR,C.c_uint,C.c_uint,C.c_size_t],video)
        register("input_poll",None,[],lambda:None)
        register("input_state",C.c_int16,[C.c_uint]*4,lambda *a:0)
        register("audio_sample",None,[C.c_int16,C.c_int16],lambda a,b:None)
        register("audio_sample_batch",C.c_size_t,[PTR,C.c_size_t],lambda p,n:n)
        self.lib.retro_init()
        self.lib.retro_load_game.restype=C.c_bool
    def render(self,g):
        p=ROM/g["dir"]/g["file"]
        if p.suffix.lower()==".zip":
            with zipfile.ZipFile(p) as f:
                name=next(n for n in f.namelist() if n.lower().endswith((".nes",".sfc",".smc",".fig")))
                data=f.read(name)
        else:name=p.name;data=p.read_bytes()
        path=ROOT/"build/thumbnail-tools"/(str(os.getpid())+Path(name).suffix)
        path.write_bytes(data)
        buf=C.create_string_buffer(data);info=Game(str(path).encode(),C.cast(buf,PTR),len(data),None)
        self.want=False
        if not self.lib.retro_load_game(C.byref(info)):return
        try:
            best=None;score=0
            for t in range(690):
                self.want=t in (149,329,539,689)
                if self.want:self.frame=None
                self.lib.retro_run()
                if not self.want or self.frame is None:continue
                image=self.frame.resize((152,112),Image.Resampling.LANCZOS)
                value=image.convert("L").entropy()
                if value>score and max(ImageStat.Stat(image).stddev)>15:best=image;score=value
                if score>4.5:break
            if best and score>0.65:best.save(OUT/(str(g["id"])+".jpg"),quality=80)
        finally:self.lib.retro_unload_game()

cores={}
def render(g):
    if (OUT/(str(g["id"])+".jpg")).exists():return
    k="fceumm" if g["platform"]=="nes" else "snes9x"
    try:
        if k not in cores:cores[k]=Capture(k)
        cores[k].render(g)
    except Exception as e:print(g["id"],repr(e),flush=True)

if __name__=="__main__":
    OUT.mkdir(exist_ok=True)
    games=[g for g in json.loads((ROOT.parent/"game4/games.json").read_text("utf8")) if g["platform"] in ("nes","snes")]
    with mp.Pool(7,maxtasksperchild=120) as workers:
        for i,_ in enumerate(workers.imap_unordered(render,games,chunksize=4)):
            if i%500==499:print("Processed",i+1,flush=True)
