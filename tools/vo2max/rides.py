"""Fahrten einheitlich als 1-Hz-Reihen laden, aus intervals.icu-Streams oder aus extrahierten FIT-Dateien.

Zeitachse: Sekunden seit Start. Aufzeichnungslücken (Pausen) bleiben als NaN-Bereiche erhalten, damit kein
Auswertefenster über eine Lücke hinwegläuft. Lücken bis MAX_FILL_S Sekunden (Smart Recording) werden mit dem
letzten Wert gefüllt.
"""
from __future__ import annotations

import gzip
import json
from dataclasses import dataclass
from pathlib import Path

import numpy as np

MAX_FILL_S = 5          # so lange gilt ein Messwert weiter, wenn die nächste Sekunde fehlt
MAX_LEN_S = 24 * 3600   # Schutz gegen unsinnige Zeitstempel


@dataclass
class Ride:
    hr: np.ndarray       # 1/min, NaN = kein Messwert
    p: np.ndarray        # W, NaN = kein Messwert (0 W ist ein gültiger Wert: Rollen)
    cad: np.ndarray
    temp: np.ndarray

    def __len__(self):
        return len(self.hr)


def to_1hz(t, cols, max_fill=MAX_FILL_S):
    """Werte je Zeitstempel (Sekunden, aufsteigend) auf ein 1-s-Raster legen."""
    t = np.asarray(t, dtype=float)
    ok = np.isfinite(t)
    t = t[ok].astype(np.int64)
    cols = [np.asarray(c, dtype=float)[ok] if c is not None else None for c in cols]
    if len(t) == 0:
        return [np.empty(0) for _ in cols]
    keep = np.concatenate(([True], np.diff(np.maximum.accumulate(t)) > 0))   # doppelte/rückwärtige Stempel weg
    t = t[keep]
    t0, n = t[0], int(min(t[-1] - t[0] + 1, MAX_LEN_S))
    idx = t - t0
    inside = idx < n
    idx = idx[inside]
    gap = np.diff(np.append(idx, n))             # bis zum nächsten Messpunkt
    hold = np.minimum(gap, max_fill if max_fill > 0 else 1)
    pos = np.repeat(idx, hold) + (np.arange(hold.sum()) - np.repeat(np.cumsum(hold) - hold, hold))
    src = np.repeat(np.arange(len(idx)), hold)
    m = pos < n
    out = []
    for c in cols:
        a = np.full(n, np.nan)
        if c is not None:
            c = c[keep][inside]
            a[pos[m]] = c[src[m]]
        out.append(a)
    return out


def from_icu(path) -> Ride | None:
    with gzip.open(path, "rt", encoding="utf-8") as f:
        raw = json.load(f)
    s = {x["type"]: x.get("data") for x in raw} if isinstance(raw, list) else raw
    if not s.get("time") or not s.get("watts") or not s.get("heartrate"):
        return None
    n = len(s["time"])

    def col(name):
        d = s.get(name)
        if d is None or len(d) != n:
            return None
        return np.array([np.nan if v is None else v for v in d], dtype=float)

    hr, p, cad, temp = to_1hz(s["time"], [col("heartrate"), col("watts"), col("cadence"), col("temp")])
    return Ride(np.where(hr > 0, hr, np.nan), p, cad, temp)


def raw_hr(path):
    """Ungekappter Puls zu einem intervals.icu-Stream als 1-Hz-Reihe; None, wenn er nicht geholt wurde."""
    p = Path(path).parent.parent / "rawhr" / Path(path).name
    if not p.exists():
        return None
    with gzip.open(p, "rt", encoding="utf-8") as f:
        s = {x["type"]: x.get("data") for x in json.load(f)}
    return to_1hz(s["time"], [np.array([np.nan if v is None else v for v in s["raw_heartrate"]], dtype=float)])[0]


def from_fit(path) -> Ride:
    z = np.load(path)
    hr, p, cad, temp = to_1hz(z["t"], [z["hr"], z["p"], z["cad"], z["temp"]])
    return Ride(np.where(hr > 0, hr, np.nan), p, cad, temp)
