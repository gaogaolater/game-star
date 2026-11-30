"""Pack local catalog previews and captured frames into a seekable offline asset."""
from collections import defaultdict,Counter
from pathlib import Path
import io,json,re,struct,zlib
from PIL import Image,ImageStat

ROOT=Path(__file__).resolve().parents[1]
def main():
    games=json.loads((ROOT.parent/"game4/games.json").read_text("utf8"))
    by_name=defaultdict(list)
    for g in games:
        by_name[g["platform"],Path(g["file"]).stem.casefold()].append(g)
    asset=ROOT/"vendor/artwork"
    asset.mkdir(parents=True,exist_ok=True)
    ranges={}; stats=Counter()
    with (asset/"thumbs.pack").open("wb") as out:
        def add(items,data,source):
            if not items:return
            span=[out.tell(),len(data)]
            out.write(data)
            for g in items:
                ranges[g["platform"]+"/"+g["file"]]=span
                stats[source]+=1
        for directory,p in [("000","arcade"),("003","md"),("004","gba"),("005","gb"),("006","gbc"),("007","psx")]:
            archive=Path("D:/game/模拟器")/directory/(directory+".dat")
            with archive.open("rb") as f:
                while True:
                    head=f.read(30)
                    if head[:4]!=b"WQW\x03":break
                    _,_,_,method,_,_,crc,size,rawsize,n,e=struct.unpack("<4s5H3I2H",head)
                    name=bytes(c^229 for c in f.read(n)).decode("gb18030",errors="replace")
                    f.read(e);payload=f.read(size)
                    if rawsize!=568*284*2 or not name.lower().endswith("_000.raw"):continue
                    matched=[g for g in by_name.get((p,name[:-8].casefold()),[])
                             if p+"/"+g["file"] not in ranges]
                    if not matched:continue
                    try:raw=zlib.decompress(payload,-15) if method==8 else payload
                    except zlib.error:continue
                    if zlib.crc32(raw)!=crc:continue
                    img=Image.frombytes("RGB",(568,284),raw,"raw","BGR;16").resize((152,112),Image.Resampling.LANCZOS)
                    if max(ImageStat.Stat(img).stddev)<6:continue
                    b=io.BytesIO();img.save(b,"JPEG",quality=82);add(matched,b.getvalue(),"archive")
        for g in games:
            path=ROOT/"build/cart-images"/(str(g["id"])+".jpg")
            if path.exists():add([g],path.read_bytes(),"capture")
        # A regional revision can share the exact same named game's preview.
        families={}
        for g in games:
            key=g["platform"]+"/"+g["file"]
            if key in ranges:families.setdefault((g["platform"],g["title"].casefold()),ranges[key])
        for g in games:
            key=g["platform"]+"/"+g["file"];match=families.get((g["platform"],g["title"].casefold()))
            if key not in ranges and match:ranges[key]=match;stats["same-title"]+=1
    (asset/"thumbs.json").write_text(json.dumps(ranges,ensure_ascii=False,separators=(",",":")),"utf8")
    print(len(games),sum(g["platform"]+"/"+g["file"] in ranges for g in games),stats,flush=True)

if __name__=="__main__":main()
