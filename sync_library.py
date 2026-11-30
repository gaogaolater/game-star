"""Synchronize the indexed game4 ROMs to the specified Android device."""
import argparse
from collections import defaultdict
import json
import os
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parent
DEST = "/sdcard/Android/media/io.game4.pocket/game4"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("serial")
    parser.add_argument("--roms", type=Path, default=Path("D:/game/模拟器"))
    parser.add_argument("--index", type=Path, default=ROOT.parent / "game4/games.json")
    args = parser.parse_args()
    adb = ["adb", "-s", args.serial]

    def inventory():
        rows = subprocess.check_output(adb + ["shell", f"cd {DEST} && find . -type f -printf '%P\\t%s\\n'"]).decode("utf8")
        return {name: int(size) for name, size in (row.rsplit("\t", 1) for row in rows.splitlines())}

    groups = defaultdict(list)
    sizes = {}
    catalog = []
    for game in json.loads(args.index.read_text("utf8")):
        directory, name = game["dir"], game["file"]
        assert directory in {"000","001","002","003","004","005","006","007","Roms"}
        assert Path(name).name == name
        rel = directory + "/" + name
        sizes[rel] = (args.roms / rel).stat().st_size
        groups[directory].append(rel)
        catalog.append(dict(id=str(game["id"]), title=game["cn"] or game["title"],
                            file=name, platform=game["platform"], folder=directory))
    subprocess.run(adb + ["shell", "mkdir", "-p", DEST], check=True)
    existing = inventory()
    print(f"{len(catalog)} games, {sum(sizes.values()):,} bytes", flush=True)
    # Hard links let adb push batches while excluding backups, tools and existing ROMs.
    # The staging directory is on the ROM volume to avoid duplicating the library.
    with tempfile.TemporaryDirectory(prefix="game4-sync-", dir=args.roms.parent) as stage:
        for group, paths in groups.items():
            todo = [p for p in paths if existing.get(p) != sizes[p]]
            if not todo:
                continue
            (Path(stage) / group).mkdir()
            for p in todo:
                os.link(args.roms / p, Path(stage) / p)
            print(f"{group}: copying {len(todo)} files, {sum(sizes[p] for p in todo):,} bytes", flush=True)
            subprocess.run(adb + ["push", "-z", "zstd" if group == "007" else "none",
                                  str(Path(stage)/group), DEST+"/"], check=True)
        final = inventory()
        bad = [p for p, size in sizes.items() if final.get(p) != size]
        if bad:
            raise RuntimeError(f"{len(bad)} missing or incomplete ROMs, first: {bad[0]}")
        manifest = Path(stage) / "catalog.json"
        manifest.write_text(json.dumps(catalog, ensure_ascii=False, separators=(",",":")), "utf8")
        subprocess.run(adb + ["push", str(manifest), DEST+"/catalog.tmp"], check=True)
        subprocess.run(adb + ["shell", "mv", DEST+"/catalog.tmp", DEST+"/catalog.json"], check=True)
    print(f"Verified {len(sizes)} ROM paths and byte lengths; catalog published.", flush=True)


if __name__ == "__main__":
    main()
