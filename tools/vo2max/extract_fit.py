"""Aktivitäten aus FIT-Dateien ausziehen: Übersicht (Parquet) und Sekundenwerte je Einheit (npz).

Aufruf: python extract_fit.py <ordner mit .fit> <liste.json|-> <ausgabeordner>
  liste.json: Liste von Dateinamen oder Zeilen, deren erstes Element der Dateiname ist; "-" = alle Dateien.

Es werden KEINE Positionsdaten gelesen. Dateinamen landen in der Ausgabe so, wie sie im Ordner stehen
(vorher anonymisieren, Garmin-Exportnamen enthalten die Mailadresse).
"""
import json
import sys
from concurrent.futures import ProcessPoolExecutor
from pathlib import Path

import numpy as np
import pandas as pd

import fitlite

WANTED = {0, 3, 7, 12, 18, 20, 21, 23, 79, 140, 216, 229}


def _arr(recs, num, dtype=np.float32):
    return np.array([np.nan if (v := r.get(num)) is None or isinstance(v, (tuple, bytes)) else v for r in recs],
                    dtype=dtype)


def _first(rows, num):
    for r in rows:
        v = r.get(num)
        if v is not None and not isinstance(v, (tuple, bytes)):
            return v
    return None


def one(job):
    path, out = job
    name = Path(path).stem
    try:
        with open(path, "rb") as f:
            m = fitlite.read(f.read(), WANTED)
    except Exception as e:
        return {"file": name, "error": f"{type(e).__name__}: {e}"}
    ses, rec = m[18], m[20]
    s0 = ses[0] if ses else {}
    ts = [r.get(253) for r in rec]
    ok = [i for i, t in enumerate(ts) if isinstance(t, int)]
    rec = [rec[i] for i in ok]
    t = np.array([ts[i] for i in ok], dtype=np.int64) + fitlite.FIT_EPOCH
    row = {
        "file": name, "error": None,
        "manufacturer": _first(m[0], 1), "product": _first(m[0], 2), "serial": _first(m[0], 3),
        "created": _first(m[0], 4), "n_rec": len(rec), "n_ses": len(ses),
        "start": s0.get(2), "sport": s0.get(5), "sub_sport": s0.get(6),
        "elapsed": (s0.get(7) or 0) / 1000, "timer": (s0.get(8) or 0) / 1000,
        "ses_avg_hr": s0.get(16), "ses_max_hr": s0.get(17), "ses_avg_p": s0.get(20), "ses_np": s0.get(34),
        "ses_thr_p": s0.get(45), "indoor": s0.get(110),
        # user_profile: Gewicht (0,1 kg), Ruhepuls, HFmax-Vorgaben
        "up_weight": (_first(m[3], 4) or np.nan) / 10, "up_rhr": _first(m[3], 8),
        "up_hrmax_run": _first(m[3], 9), "up_hrmax_bike": _first(m[3], 10), "up_hrmax": _first(m[3], 11),
        # zones_target
        "zt_hrmax": _first(m[7], 1), "zt_lthr": _first(m[7], 2), "zt_ftp": _first(m[7], 3),
        # time_in_zone
        "tz_hrmax": _first(m[216], 11), "tz_rhr": _first(m[216], 12), "tz_lthr": _first(m[216], 13),
        "tz_ftp": _first(m[216], 15),
        # max_met_data (229): Aktualisierungszeit, Wert x10, Sport, Unterart, Kategorie, kalibriert, HF-/v-Quelle
        "mm_n": len(m[229]),
        "mm_json": json.dumps([{str(k): v for k, v in r.items() if not isinstance(v, bytes)} for r in m[229]]) if m[229] else None,
        "m140_json": json.dumps([{str(k): v for k, v in r.items() if not isinstance(v, bytes)} for r in m[140]]) if m[140] else None,
        "m79_json": json.dumps([{str(k): v for k, v in r.items() if not isinstance(v, bytes)} for r in m[79]]) if m[79] else None,
        "devices": json.dumps(sorted({(r.get(2), r.get(4), r.get(1)) for r in m[23] if isinstance(r.get(2), int)}, key=str)),
    }
    if len(rec):
        hr, p, cad = _arr(rec, 3), _arr(rec, 7), _arr(rec, 4)
        v = _arr(rec, 73) / 1000
        v = np.where(np.isnan(v), _arr(rec, 6) / 1000, v)
        alt = _arr(rec, 78) / 5 - 500
        alt = np.where(np.isnan(alt), _arr(rec, 2) / 5 - 500, alt)
        temp = _arr(rec, 13)
        row.update(n_hr=int(np.isfinite(hr).sum()), n_p=int(np.isfinite(p).sum()),
                   max_hr=float(np.nanmax(hr)) if np.isfinite(hr).any() else np.nan,
                   first_t=int(t.min()), last_t=int(t.max()),
                   temp_mean=float(np.nanmean(temp)) if np.isfinite(temp).any() else np.nan)
        ev = [(r.get(253), r.get(1)) for r in m[21] if r.get(0) == 0 and r.get(253) is not None]
        np.savez_compressed(Path(out) / f"{name}.npz", t=t, hr=hr, p=p, cad=cad, v=v, alt=alt, temp=temp,
                            ev=np.array([(a + fitlite.FIT_EPOCH, b if b is not None else -1) for a, b in ev], dtype=np.int64).reshape(-1, 2))
    return row


def main(folder, listing, out):
    folder, out = Path(folder), Path(out)
    (out / "streams").mkdir(parents=True, exist_ok=True)
    if listing == "-":
        names = [p.name for p in folder.glob("*.fit")]
    else:
        names = [x if isinstance(x, str) else x[0] for x in json.loads(Path(listing).read_text())]
    with ProcessPoolExecutor(8) as ex:
        rows = list(ex.map(one, [(str(folder / n), str(out / "streams")) for n in names], chunksize=16))
    df = pd.DataFrame(rows)
    df.to_parquet(out / "activities.parquet")
    print(len(df), "Dateien,", int(df["error"].notna().sum()), "Fehler:", df["error"].dropna().value_counts().to_dict())


if __name__ == "__main__":
    main(*sys.argv[1:4])
