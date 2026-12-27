"""Gleitfenster-Kennwerte je Fahrt: mittlere Leistung, Herzfrequenz, Stetigkeit, Trend.

Alle Kennwerte beruhen auf einem 1-Hz-Raster (rides.Ride). Ein Fenster gilt nur, wenn es keine Lücke enthält:
fehlende Sekunden machen es ungültig, statt still überbrückt zu werden.
"""
from __future__ import annotations

import numpy as np

from rides import Ride

MAX_W, MAX_HR, MIN_HR = 2000.0, 240.0, 30.0


def clean(r: Ride):
    p = np.where((r.p >= 0) & (r.p <= MAX_W), r.p, np.nan)
    hr = np.where((r.hr >= MIN_HR) & (r.hr <= MAX_HR), r.hr, np.nan)
    return p, hr


def _cs(x):
    return np.concatenate(([0.0], np.cumsum(x)))


def rolling_mean(x, n):
    """Nachlaufendes Mittel über n Sekunden; NaN, wenn eine Sekunde fehlt."""
    bad = np.isnan(x)
    c, b = _cs(np.where(bad, 0.0, x)), _cs(bad.astype(float))
    out = np.full(len(x), np.nan)
    if len(x) >= n:
        s = (c[n:] - c[:-n]) / n
        s[(b[n:] - b[:-n]) > 0] = np.nan
        out[n - 1:] = s
    return out


def windows(r: Ride, length: int, step: int = 15, hr_tail: int = 60, smooth: int = 30) -> dict[str, np.ndarray]:
    """Kennwerte aller vollständigen Fenster der Länge `length`.

    p      mittlere Leistung im Fenster            p_sd   Streuung der 30-s-Mittel der Leistung
    p_half Unterschied zweite minus erste Hälfte   hr     mittlere HF, hr_tail HF der letzten Sekunden
    hr_sd  Streuung der HF                         hr_slope  HF-Trend in 1/min je Fenster
    zero   Anteil Sekunden mit < 20 W              prev   mittlere Leistung der 180 s vor dem Fenster (NaN am Anfang)
    t      Fensteranfang in Sekunden seit Start
    """
    p, hr = clean(r)
    n = len(p)
    keys = ("t", "p", "p_sd", "p_half", "hr", "hr_tail", "hr_sd", "hr_slope", "zero", "prev")
    if n < length + 1:
        return {k: np.empty(0) for k in keys}
    start = np.arange(0, n - length + 1, step)
    end = start + length
    bad = _cs((np.isnan(p) | np.isnan(hr)).astype(float))
    ok = (bad[end] - bad[start]) == 0
    start, end = start[ok], end[ok]
    if len(start) == 0:
        return {k: np.empty(0) for k in keys}
    p0, h0 = np.nan_to_num(p), np.nan_to_num(hr)
    cp, ch, ch2 = _cs(p0), _cs(h0), _cs(h0 * h0)
    tt = np.arange(n, dtype=float)
    cth = _cs(tt * h0)
    ps = rolling_mean(p, smooth)
    ps0 = np.nan_to_num(ps)
    cs1, cs2 = _cs(ps0), _cs(ps0 * ps0)
    mid = start + length // 2
    mp = (cp[end] - cp[start]) / length
    mh = (ch[end] - ch[start]) / length
    # Streuung der geglätteten Leistung: nur Sekunden, deren 30-s-Mittel ganz im Fenster liegt
    a = start + smooth - 1
    m = end - a
    ms = (cs1[end] - cs1[a]) / m
    vs = np.maximum((cs2[end] - cs2[a]) / m - ms * ms, 0)
    sum_t = (start + end - 1) / 2.0
    var_t = (length * length - 1) / 12.0
    slope = ((cth[end] - cth[start]) / length - sum_t * mh) / var_t
    cz = _cs((p0 < 20).astype(float))
    prev = np.full(len(start), np.nan)
    has = start >= 180
    prev[has] = (cp[start[has]] - cp[start[has] - 180]) / 180
    return dict(
        t=start.astype(float), p=mp, p_sd=np.sqrt(vs),
        p_half=(cp[end] - cp[mid]) / (end - mid) - (cp[mid] - cp[start]) / (mid - start),
        hr=mh, hr_tail=(ch[end] - ch[end - hr_tail]) / hr_tail,
        hr_sd=np.sqrt(np.maximum((ch2[end] - ch2[start]) / length - mh * mh, 0)),
        hr_slope=slope * length, zero=(cz[end] - cz[start]) / length, prev=prev,
    )
