"""FIT-Dateien aus dem Garmin-Export entpacken und die Aktivitäten darunter auflisten.

Aufruf: python unpack_fit.py <Garmin-Exportordner> <ausgabeordner>
Ergebnis: <ausgabe>/fit/*.fit und <ausgabe>/activity_files.json (nur Dateien vom Typ „Aktivität“).

Die Dateinamen im Export enthalten die Mailadresse. Abgelegt wird deshalb nur die Zahl am Ende des Namens.
"""
import collections
import hashlib
import json
import re
import sys
import zipfile
from concurrent.futures import ProcessPoolExecutor
from pathlib import Path

import fitlite

ACTIVITY = 4        # file_id.type


def unpack(export: Path, out: Path) -> int:
    seen, total = collections.Counter(), 0
    for z in sorted(export.rglob("DI-Connect-Uploaded-Files/*.zip")):
        with zipfile.ZipFile(z) as zf:
            if zf.testzip() is not None:
                raise SystemExit(f"Archiv beschädigt: {z.name}")
            for info in zf.infolist():
                base = Path(info.filename).name
                if info.is_dir() or not base.lower().endswith(".fit"):
                    continue
                digits = re.findall(r"\d{5,}", base)
                stem = digits[-1] if digits else hashlib.sha1(base.encode()).hexdigest()[:12]
                seen[stem] += 1
                target = out / f"{stem}{'' if seen[stem] == 1 else '_' + str(seen[stem])}.fit"
                if not target.exists() or target.stat().st_size != info.file_size:
                    target.write_bytes(zf.read(info))
                total += 1
    return total


def kind(path: str):
    try:
        with open(path, "rb") as f:
            rows = fitlite.read(f.read(4096), {0}, first_only=True)[0]
        return Path(path).name, rows[0].get(0) if rows else None
    except (fitlite.FitError, IndexError, ValueError):
        return Path(path).name, None


def main(export, out):
    export, out = Path(export), Path(out)
    (out / "fit").mkdir(parents=True, exist_ok=True)
    print("FIT-Dateien:", unpack(export, out / "fit"))
    with ProcessPoolExecutor(6) as ex:
        rows = list(ex.map(kind, [str(p) for p in (out / "fit").glob("*.fit")], chunksize=400))
    names = sorted(n for n, k in rows if k == ACTIVITY)
    (out / "activity_files.json").write_text(json.dumps(names))
    print("davon Aktivitäten:", len(names))


if __name__ == "__main__":
    main(*sys.argv[1:3])
