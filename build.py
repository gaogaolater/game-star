"""Build an offline ARM64 Game4 APK with the Android SDK, NDK and a JDK."""
import argparse
import concurrent.futures
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import zipfile

ROOT = Path(__file__).resolve().parent
OUT = ROOT / "build"
ASSETS = OUT / "assets"
LIB = OUT / "lib/arm64-v8a"
SYSTEM_FILES = ROOT / "vendor/system"
CORES = ["fceumm", "snes9x", "genesis_plus_gx", "mgba", "gambatte", "fbneo", "pcsx_rearmed","dosbox_pure"]
# Source folder, original filename, display name, optional cached gameplay image.
PICKS = [
    ("002", "Super Mario World (USA).zip", "超级马里奥世界", "63da528707827655120cea47c06b7fb9"),
    ("002", "Street Fighter II (Europe).zip", "街头霸王 II", "2fcdfd561dc098dcb3ad6d554d5162eb"),
    ("004", "Advance Wars(EU).zip", "高级战争", "62a8242245b3beb27012cc7787dbb90b"),
    ("001", "2010 - Street Fighter (Japan).zip", "街头霸王 2010", "a9612ad69e11cdf7160740acc254d08b"),
    ("001", "Contra (USA).zip", "魂斗罗", ""),
    ("000", "1942.zip", "1942", ""),
    ("003", "Asterix - Big Rescue.zip", "阿斯特里克斯大营救", ""),
    ("005", "Adventure Island.zip", "冒险岛", ""),
    ("006", "Tetris DX.zip", "俄罗斯方块 DX", ""),
    ("007", "Calcolo!.iso", "Calcolo!", ""),
    ("001", "Choujikuu Yousai - Macross (Japan).zip", "超时空要塞", "2080998e7d67a2547c1adc670bf1260f"),
    ("001", "Dragon Ball Z III - Ressen Jinzou Ningen (Japan).zip", "七龙珠 Z III", "ccbfaae07fd4ac057d3068f947726832"),
]

def run(*args, cwd=ROOT):
    subprocess.run([str(x) for x in args], cwd=cwd, check=True)

def fetch(core):
    folder = ROOT / "vendor/arm64-v8a"
    folder.mkdir(parents=True, exist_ok=True)
    lib = folder / ("lib" + core + ".so")
    if lib.exists():
        return
    archive = folder / (core + ".zip")
    name = core + "_libretro_android.so"
    run("curl.exe", "-fsSL", "--retry", "2", "-o", archive,
        "https://buildbot.libretro.com/nightly/android/latest/arm64-v8a/" + name + ".zip")
    with zipfile.ZipFile(archive) as z:
        data = z.read(name)
    if data[:4] != b"\x7fELF" or int.from_bytes(data[18:20], "little") != 183:
        raise ValueError("Invalid ARM64 library " + name)
    temp = lib.with_suffix(".part")
    temp.write_bytes(data)
    temp.replace(lib)
    archive.unlink()

def build():
    parser = argparse.ArgumentParser()
    parser.add_argument("--cores-only", action="store_true")
    parser.add_argument("--game4", type=Path, default=ROOT.parent / "game4")
    parser.add_argument("--roms", type=Path, default=Path("D:/game/模拟器"))
    parser.add_argument("--pal",type=Path,default=Path("D:/game/仙剑系列/PAL/PAL_DOS"))
    args = parser.parse_args()
    with concurrent.futures.ThreadPoolExecutor(7) as pool:
        list(pool.map(fetch, CORES))
    if args.cores_only:
        return
    sdk = Path(os.getenv("ANDROID_HOME", "C:/Program Files (x86)/Android/android-sdk"))
    ndk = Path(os.environ["ANDROID_NDK_HOME"])
    bt = sdk / "build-tools/36.0.0"
    android = sdk / "platforms/android-36/android.jar"
    zxing = ROOT / "vendor/zxing-core-3.5.4.jar"
    websocket = ROOT / "vendor/Java-WebSocket-1.6.0.jar"
    slf4j = ROOT / "vendor/slf4j-api-2.0.17.jar"
    for folder in [ASSETS / "roms", ASSETS / "art", LIB, OUT / "classes", OUT / "dex"]:
        folder.mkdir(exist_ok=True, parents=True)
    catalog = json.loads((args.game4 / "games.json").read_text("utf8"))
    lookup = {(g["dir"], g["file"]): g for g in catalog}
    games = []
    for directory, filename, title, art in PICKS:
        game = lookup[directory, filename]
        dest = "roms/" + directory + "/" + filename
        target = ASSETS / dest
        target.parent.mkdir(exist_ok=True)
        shutil.copy2(args.roms / directory / filename, target)
        if art:
            shutil.copy2(args.game4 / "thumbs" / (art + ".png"), ASSETS / "art" / (art + ".png"))
        games.append(dict(id=str(game["id"]), title=title, file=filename, platform=game["platform"], asset=dest, art=art))
    for name in ("thumbs.json","thumbs.pack"):
        shutil.copy2(ROOT/"vendor/artwork"/name,ASSETS/name)
    dos=ASSETS/"roms/dos"
    dos.mkdir(exist_ok=True)
    with zipfile.ZipFile(dos/"PAL.dosz","w",zipfile.ZIP_DEFLATED) as z:
        for f in sorted(args.pal.iterdir()):
            if f.is_file() and (f.suffix.lower() in {".mkf",".rpg",".msg",".drv",".dat",".asc",".fon"} or f.name.upper()=="PAL.EXE"):
                z.write(f,f.name.upper())
    llvm=ndk/"toolchains/llvm/prebuilt/windows-x86_64/bin"
    run(llvm/"clang.exe","--target=i386-none-elf","-c",ROOT/"tools/startrail.s","-o",OUT/"startrail.o")
    run(llvm/"ld.lld.exe","-m","elf_i386","-Ttext=0x100","--oformat=binary",OUT/"startrail.o","-o",OUT/"STAR.COM")
    with zipfile.ZipFile(dos/"STAR.dosz","w",zipfile.ZIP_DEFLATED) as z:z.write(OUT/"STAR.COM","STAR.COM")
    for gid,title,name in [("dos-pal","仙剑奇侠传","PAL.dosz"),("dos-star","星迹寻踪","STAR.dosz")]:
        games.insert(1,dict(id=gid,title=title,file=name,platform="dos",asset="roms/dos/"+name))
    games.insert(3,dict(id="android-vice-city",title="GTA：罪恶都市",file="Grand Theft Auto Vice City",platform="android"))
    (ASSETS / "games.json").write_text(json.dumps(games, ensure_ascii=False), "utf8")
    (ASSETS / "index.json").write_text(json.dumps([[g["file"],g["platform"],g["cn"] or g["title"]] for g in catalog], ensure_ascii=False), "utf8")
    for core in CORES:
        shutil.copy2(ROOT / "vendor/arm64-v8a" / ("lib"+core+".so"), LIB)
    clang = ndk / "toolchains/llvm/prebuilt/windows-x86_64/bin/aarch64-linux-android28-clang.cmd"
    run(clang, "-O3", "-std=c11", "-Wall", "-Wextra", "-shared", "-fPIC", "-Wl,-z,max-page-size=16384",
        ROOT / "native/host.c", "-o", LIB / "libgame4.so", "-landroid", "-laaudio", "-ldl", "-llog")
    for compiled in (OUT/"classes").rglob("*.class"):
        compiled.unlink()
    for dex_file in (OUT/"dex").glob("*.dex"):
        dex_file.unlink()
    dependencies = (zxing, websocket, slf4j)
    classpath = os.pathsep.join(str(path) for path in (android, *dependencies))
    run("javac", "-encoding", "UTF-8", "--release", "8", "-classpath", classpath, "-d", OUT/"classes", *sorted((ROOT/"src").glob("*.java")))
    run("jar", "cf", OUT/"app.jar", "-C", OUT/"classes", ".")
    run(bt/"d8.bat", "--lib", android, "--min-api", "28", "--output", OUT/"dex", OUT/"app.jar", *dependencies)
    packed = OUT/"base.apk"
    run(bt/"aapt.exe", "package", "-f","-0","pack", "-M", ROOT/"AndroidManifest.xml", "-S", ROOT/"res", "-A", ASSETS, "-I", android, "-F", packed)
    with zipfile.ZipFile(packed, "a") as z:
        for core in CORES:
            for file in sorted((SYSTEM_FILES / core).glob("*")):
                if file.is_file():
                    z.write(file, f"assets/system/{core}/{file.name}", zipfile.ZIP_DEFLATED)
        for dex_file in sorted((OUT/"dex").glob("classes*.dex")):
            z.write(dex_file, dex_file.name, zipfile.ZIP_DEFLATED)
        for lib in LIB.glob("*.so"):
            z.write(lib, "lib/arm64-v8a/" + lib.name, zipfile.ZIP_DEFLATED)
    aligned = OUT/"aligned.apk"
    run(bt/"zipalign.exe", "-f", "4", packed, aligned)
    key = Path.home()/".android/game4-local.jks"
    if not key.exists():
        key.parent.mkdir(exist_ok=True)
        run("keytool", "-genkeypair", "-keystore", key, "-storepass", "android", "-keypass", "android", "-alias", "game4", "-keyalg", "RSA", "-validity", "10000", "-dname", "CN=Game4 Local Build")
    apk = ROOT/"Game4-Android.apk"
    run(bt/"apksigner.bat", "sign", "--ks", key, "--ks-pass", "pass:android", "--out", apk, aligned)
    run(bt/"apksigner.bat", "verify", apk)
    print(apk, hashlib.sha256(apk.read_bytes()).hexdigest())

if __name__ == "__main__":
    build()
