"""Vergleichswerte für die Gegenprobe Kotlin gegen Python (Vo2maxParityTest liest sie; ohne Ordner wird er übersprungen).

Aufruf: python parity.py <arbeitsordner>
Ergebnis: <arbeitsordner>/parity.json mit Rohwert, Fensterzahl, HF-Anteil und höchstem Puls jeder Fahrt sowie dem
gezeigten Verlauf. Zu Fahrten an der HFmax gehört die ungekappte Pulsreihe (icu_fetch.py <ordner> rawhr).
"""
import json
import sys
from concurrent.futures import ProcessPoolExecutor
from pathlib import Path

import pandas as pd

import method
import rides


def one(job):
    path, hr_max, kg = job
    r = rides.from_icu(path)
    e = method.ride_estimate(r.p, r.hr, hr_max, kg) if r else None
    raw = rides.raw_hr(path)
    return (None if e is None else dict(raw=e.raw, windows=e.windows, hr_share=e.hr_share),
            method.peak_hr(r.hr) if r else None, None if raw is None else method.peak_hr(raw))


def main(work):
    work = Path(work)
    L = pd.read_parquet(work / "labels.parquet").sort_values("t0")
    L["day"] = (pd.to_datetime(L.d).dt.normalize() - pd.Timestamp("1970-01-01")).dt.days
    with ProcessPoolExecutor(8) as ex:
        est = list(ex.map(one, [(str(work / f"icu/streams/{i}.json.gz"), float(h), float(k)) for i, h, k in zip(L.id, L.athlete_max_hr, L.icu_weight)], chunksize=8))
    rows = [dict(id=i, day=int(d), hr_max=float(h), kg=float(k), indoor=bool(n), temp=None if pd.isna(t) else float(t), result=e, peak=p, raw_peak=q)
            for i, d, h, k, n, t, (e, p, q) in zip(L.id, L.day, L.athlete_max_hr, L.icu_weight, L.indoor, L.average_temp, est)]
    used = [r for r in rows if r["result"] and not method.is_hot(r["indoor"], r["temp"])]
    hist = method.history([r["day"] for r in used], [r["result"]["raw"] for r in used],
                          [min(r["result"]["windows"], method.FULL_WINDOWS) / method.FULL_WINDOWS for r in used])
    out = dict(version=method.VERSION, rides=rows, history=[dict(day=p.day, value=p.value, mass=p.mass) for p in hist])
    (work / "parity.json").write_text(json.dumps(out), encoding="utf-8")
    print(len(rows), "Fahrten,", sum(r["result"] is not None for r in rows), "mit Schätzung,", len(hist), "Stände im Verlauf,",
          sum(r["raw_peak"] is not None for r in rows), "mit ungekapptem Puls")


if __name__ == "__main__":
    main(sys.argv[1])
