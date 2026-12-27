"""Ist die hinterlegte HFmax belegt? Höchster Puls je Radfahrt nach Sensor, Gegenprobe Schlag für Schlag.

Aufruf: python hfmax.py <arbeitsordner> <ergebnisordner>
Erwartet: fit/ und activity_files.json (unpack_fit.py), garmin/streams (extract_fit.py), icu/activities.json.gz,
          icu/streams und icu/rawhr (icu_fetch.py)
Ergebnis: hfmax.csv (je Fahrt), hfmax_schlaege.csv (RR-Abstände um die höchste Spitze mit RR), hfmax.json

Belegen kann eine HFmax nur ein Brustgurt. Die FIT-Dateien nennen ihn (Nachricht 23), die API nicht. TrainerRoad und
Zwift melden keinen Sensor. Gültig ist ein 10-s-Mittel ohne Sprung in der Minute davor, wie in der App (method.peak_hr).
"""
import gzip
import json
import sys
from concurrent.futures import ProcessPoolExecutor
from pathlib import Path

import numpy as np
import pandas as pd

import fitlite
import method
import rides

POLAR, GARMIN = 123, 1                      # Herstellernummern im FIT-Profil
ANT, BLE, LOCAL = 1, 3, 5                   # source_type der Gerätemeldung
E_BIKE = 28


def first(v):
    return v[0] if isinstance(v, tuple) else v


def sensor(info):
    """Woher der Puls kommt: Gerätemeldungen mit source_type (25), device_type (1), Hersteller (2)"""
    dev = {(first(d.get(25)), first(d.get(1)), first(d.get(2))) for d in info}
    strap = {m for s, t, m in dev if (s, t) in ((ANT, 120), (BLE, 1))}
    if strap:
        return "Polar-Gurt" if POLAR in strap else "Garmin-Gurt" if GARMIN in strap else "anderer Gurt"
    return "Handgelenk" if any((s, t) == (LOCAL, 10) for s, t, _ in dev) else "nicht gemeldet"


def rolling(x, w):
    """gleitendes Mittel über w Sekunden, NaN sobald eine Sekunde fehlt"""
    if len(x) < w:
        return np.array([np.nan])
    c, b = np.concatenate(([0.0], np.cumsum(np.nan_to_num(x)))), np.concatenate(([0], np.cumsum(np.isnan(x))))
    return np.where(b[w:] == b[:-w], (c[w:] - c[:-w]) / w, np.nan)


def top(x, w):
    m = rolling(x, w)
    return float(np.nanmax(m)) if np.isfinite(m).any() else np.nan


def beats(msgs):
    """RR-Abstände in s, dazu ob der Schlag zum Median seiner Umgebung passt (verlorene und doppelte Schläge fallen heraus)"""
    rr = np.array([x for m in msgs for x in (m.get(0) if isinstance(m.get(0), tuple) else (m.get(0),)) if x is not None and x != 65535], float)
    rr = np.where(rr > 10, rr / 1000, rr)
    if len(rr) < 200:
        return None
    med = pd.Series(rr).rolling(21, center=True, min_periods=5).median().values
    return rr, np.abs(rr / med - 1) <= .12


def beat_mean(rr, good, w):
    """je Startschlag: Puls aus den guten Abständen der nächsten w Sekunden, NaN bei weniger als 60 % davon"""
    c = np.concatenate(([0.0], np.cumsum(rr)))
    g, k = np.concatenate(([0.0], np.cumsum(np.where(good, rr, 0)))), np.concatenate(([0], np.cumsum(good)))
    j = np.searchsorted(c, c[:-1] + w)
    i = np.flatnonzero(j < len(c))
    j = j[i]
    ok = g[j] - g[i] >= .6 * (c[j] - c[i])
    return i, j, np.where(ok, 60 * (k[j] - k[i]) / np.maximum(g[j] - g[i], 1e-9), np.nan)


def one(job):
    path, stream = job
    d = fitlite.read(Path(path).read_bytes(), {0, 18, 20, 23, 78})
    ses = (d.get(18) or [{}])[0]
    if ses.get(5) != 2 or ses.get(6) == E_BIKE:             # nur Rad, kein E-Bike
        return None
    z = np.load(stream) if stream else None
    t, v = (z["t"], z["hr"]) if z is not None else ([m[253] for m in d.get(20, []) if m.get(253)], [m.get(3) for m in d.get(20, []) if m.get(253)])
    v = np.array([np.nan if x is None else x for x in v], float)
    if not len(v) or not np.isfinite(v).any():
        return None
    hr = rides.to_1hz(t, [v])[0]
    out = dict(datum=pd.Timestamp(int(t[0]) + (0 if t[0] > 1e9 + 2e8 else fitlite.FIT_EPOCH), unit="s"), sensor=sensor(d.get(23, [])),
               aufzeichnung={281: "TrainerRoad", 260: "Zwift"}.get(first((d.get(0) or [{}])[0].get(1)), "Radcomputer oder Uhr"),
               max=float(np.nanmax(hr)), s10=method.peak_hr(hr), roh10=top(hr, 10), roh30=top(hr, 30), roh60=top(hr, 60), rr10=np.nan)
    b = beats(d.get(78, []))
    if b is not None:
        m = beat_mean(*b, 10)[2]
        out["rr10"] = float(np.nanmax(m)) if np.isfinite(m).any() else np.nan
    return out


def main(work, out):
    work, out = Path(work), Path(out)
    names = [a[0] if isinstance(a, list) else a for a in json.loads((work / "activity_files.json").read_text(encoding="utf-8"))]
    jobs = []
    for n in names:
        s = work / "garmin/streams" / f"{Path(n).stem}.npz"
        jobs.append((str(work / "fit" / Path(n).name), str(s) if s.exists() else None))
    extra = sorted((work / "icu/original").glob("*.bin"))       # Originaldateien von Fahrten, die der Garmin-Export nicht enthält
    with ProcessPoolExecutor(6) as ex:
        done = list(ex.map(one, jobs + [(str(p), None) for p in extra], chunksize=16))
    path = [j[0] for j in jobs] + [str(p) for p in extra]
    H = pd.DataFrame([dict(r, datei=p) for r, p in zip(done, path) if r]).sort_values("datum").reset_index(drop=True)
    H.drop(columns="datei").to_csv(out / "hfmax.csv", index=False)

    # Schlag für Schlag: die Fahrt mit der höchsten Spitze, zu der RR-Abstände vorliegen
    r = H[H.rr10.notna() & (H.sensor == "Polar-Gurt")].sort_values("s10").iloc[-1]
    rr, good = beats(fitlite.read(Path(r.datei).read_bytes(), {78})[78])
    i, j, m = beat_mean(rr, good, 15)
    k = int(np.nanargmax(m))
    c = np.concatenate(([0.0], np.cumsum(rr)))
    near = (c[:-1] > c[i[k]] - 180) & (c[:-1] < c[i[k]] + 90)
    pd.DataFrame(dict(s=c[:-1][near] - c[i[k]], puls=60 / rr[near], gut=good[near])).to_csv(out / "hfmax_schlaege.csv", index=False)
    z = rr[i[k]:j[k]][good[i[k]:j[k]]]

    # Kappt intervals.icu? Ungekappte Reihe gegen die übliche
    with gzip.open(work / "icu/activities.json.gz", "rt", encoding="utf-8") as f:
        acts = {a["id"]: a for a in json.load(f)}
    cut = []
    for p in sorted((work / "icu/rawhr").glob("*.json.gz")):
        raw = rides.raw_hr(work / "icu/streams" / p.name)
        ride = rides.from_icu(work / "icu/streams" / p.name) if (work / "icu/streams" / p.name).exists() else None
        limit = acts[p.name.split(".")[0]]["athlete_max_hr"]
        if ride is not None and len(ride.hr) == len(raw) and np.nanmax(raw) > limit:
            ok = np.isfinite(raw)
            cut.append(dict(sekunden=int((raw > limit).sum()), genau=bool(np.array_equal(ride.hr[ok], np.minimum(raw[ok], limit)))))
    both = H[H.rr10.notna() & (H.roh10 >= 120)]
    res = dict(fahrten=len(H), je_sensor=H.sensor.value_counts().to_dict(),
               rr=dict(fahrten=len(both), median=float((both.rr10 - both.roh10).median()), q05=float((both.rr10 - both.roh10).quantile(.05)), q95=float((both.rr10 - both.roh10).quantile(.95))),
               schlaege=dict(datum=str(r.datum.date()), n=len(z), kuerzester=float(1000 * z.min()), laengster=float(1000 * z.max()), puls=float(m[k])),
               gekappt=dict(fahrten=len(cut), genau_an_der_grenze=sum(x["genau"] for x in cut), sekunden=sum(x["sekunden"] for x in cut)))
    (out / "hfmax.json").write_text(json.dumps(res, ensure_ascii=False, indent=1), encoding="utf-8")
    print(json.dumps(res, ensure_ascii=False))
    H["halbjahr"] = H.datum.dt.year.astype(str) + "/" + np.where(H.datum.dt.month <= 6, "1", "2")
    print(H[H.sensor != "Handgelenk"].pivot_table(index="halbjahr", columns="sensor", values="s10", aggfunc="max").round(1).to_string())


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
