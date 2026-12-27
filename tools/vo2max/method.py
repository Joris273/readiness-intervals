"""Rad-VO2max: Referenzfassung des Verfahrens der App (Kotlin: domain/CyclingVo2max.kt rechnet dasselbe).

Je Fahrt      Lückenlose 3-min-Fenster mit gleichmäßiger Leistung und HF ab 70 % HFmax. VO2 aus der Leistung:
              (12,35·P + 300) / kg. Gerade durch den Ruhepunkt (45/min | 3,5) nach kleinsten Quadraten,
              verlängert bis HFmax: Rohwert der Fahrt.
Über Fahrten  Mittelwert mit zeitlich abklingendem Gewicht (Zeitkonstante 14 Tage) und Gewicht nach nutzbarer Zeit.
Anzeige       OFFSET + SLOPE · Rohwert, geeicht am Verfahren von Garmin/Firstbeat bei gleicher HFmax und gleichem Gewicht.

Herkunft der Parameter: docs/VO2MAX.md. Jede Änderung hier verlangt VERSION + 1, auch in Kotlin.
"""
from __future__ import annotations

import math
from dataclasses import dataclass

import numpy as np

VERSION = 1

WINDOW_S, STEP_S, SKIP_S = 180, 15, 180     # Fensterlänge, Schrittweite, ausgelassener Fahrtbeginn
SMOOTH_S, HR_TAIL_S = 30, 60                # Glättung der Leistung für die Stetigkeit, HF-Mittel am Fensterende
MAX_FILL_S, MAX_LEN_S = 5, 24 * 3600        # Haltezeit eines Messwerts, Obergrenze der Fahrtdauer
MAX_W, MIN_HR, MAX_HR = 2000.0, 30.0, 240.0
MIN_POWER_W, MAX_VARIATION = 60.0, 0.10     # Mindestleistung; Streuung und Hälftenunterschied je Fenster
MIN_HR_SHARE = 0.70                         # HF-Bereich: 70 bis 100 % der HFmax
HR_REST, VO2_REST = 45.0, 3.5               # Ruhepunkt der Geraden
FULL_WINDOWS = 20                           # so viele Fenster (rund 8 min) geben volles Gewicht
HOT_C = 25.0                                # draußen darüber: Fahrt wird nicht gewertet
TAU_DAYS = 14.0
MIN_MASS, GOOD_MASS = 2.0, 4.0              # Summe der Gewichte: ab hier wird der Stand gezeigt / gilt er als gut
OFFSET, SLOPE = 11.8, 0.83                  # Eichung der Anzeige
PEAK_S, PEAK_BACK_S, PEAK_MAX_STEP = 10, 60, 5.0    # höchster Puls: 10-s-Mittel, in der Minute davor kein Sprung über 5 je s


@dataclass
class RideEstimate:
    raw: float          # Schätzung der Fahrt vor der Eichung
    windows: int
    hr_share: float     # mittlere HF der Fenster / HFmax

    @property
    def weight(self) -> float:
        return min(self.windows, FULL_WINDOWS) / FULL_WINDOWS


@dataclass
class Level:
    day: int            # Kalendertag der Fahrt (Tage seit 1970, Ortszeit)
    value: float        # angezeigter Stand nach dieser Fahrt
    mass: float         # Summe der abgeklungenen Gewichte


def to_1hz(t, *cols):
    """Messwerte auf ein Sekundenraster. Ein Wert gilt bis zum nächsten, höchstens MAX_FILL_S Sekunden; danach NaN."""
    keep, last = [], None
    for i, x in enumerate(t):
        if x is not None and (last is None or x > last):
            keep.append(i)
            last = x
    if not keep:
        return [np.empty(0) for _ in cols]
    t0 = t[keep[0]]
    n = int(min(last - t0 + 1, MAX_LEN_S))
    out = [np.full(n, np.nan) for _ in cols]
    for k, i in enumerate(keep):
        a = int(t[i] - t0)
        b = int(t[keep[k + 1]] - t0) if k + 1 < len(keep) else a + 1
        b = min(b, a + MAX_FILL_S, n)
        for o, c in zip(out, cols):
            if a < n and c[i] is not None:
                o[a:b] = c[i]
    return out


def ride_estimate(p, hr, hr_max: float, kg: float) -> RideEstimate | None:
    """p, hr: 1-Hz-Reihen mit NaN für fehlende Werte. None = keine verwertbaren Abschnitte."""
    p = np.where((p >= 0) & (p <= MAX_W), p, np.nan)
    hr = np.where((hr >= MIN_HR) & (hr <= MAX_HR), hr, np.nan)
    n = len(p)
    if n < SKIP_S + WINDOW_S:
        return None
    bad = np.concatenate(([0], np.cumsum(np.isnan(p) | np.isnan(hr))))
    cp = np.concatenate(([0.0], np.cumsum(np.nan_to_num(p))))
    ch = np.concatenate(([0.0], np.cumsum(np.nan_to_num(hr))))
    sxy = sxx = shr = 0.0
    count, half = 0, WINDOW_S // 2
    for s in range(SKIP_S, n - WINDOW_S + 1, STEP_S):
        e = s + WINDOW_S
        if bad[e] - bad[s] > 0:
            continue
        mean = (cp[e] - cp[s]) / WINDOW_S
        if mean <= MIN_POWER_W:
            continue
        limit = MAX_VARIATION * mean
        if abs((cp[e] - cp[s + half]) - (cp[s + half] - cp[s])) / half > limit:
            continue
        m = (cp[s + SMOOTH_S:e + 1] - cp[s:e - SMOOTH_S + 1]) / SMOOTH_S
        if math.sqrt(max(float(np.mean(m * m) - np.mean(m) ** 2), 0.0)) > limit:
            continue
        h = (ch[e] - ch[e - HR_TAIL_S]) / HR_TAIL_S
        if not MIN_HR_SHARE * hr_max <= h <= hr_max:
            continue
        x, y = h - HR_REST, (12.35 * mean + 300.0) / kg - VO2_REST
        sxy += x * y
        sxx += x * x
        shr += h
        count += 1
    if count == 0:
        return None
    return RideEstimate(VO2_REST + sxy / sxx * (hr_max - HR_REST), count, shr / count / hr_max)


def at_hr_max(raw, old: float, new: float):
    """Rohwert für eine andere HFmax: dieselbe Gerade, nur bis zu einem anderen Ende verlängert."""
    return VO2_REST + (raw - VO2_REST) * (new - HR_REST) / (old - HR_REST)


def peak_hr(hr) -> float | None:
    """Höchster belastbarer Puls: größtes 10-s-Mittel ohne Lücke und ohne Sprung im Fenster und in der Minute davor."""
    hr = np.where((hr >= MIN_HR) & (hr <= MAX_HR), hr, np.nan)
    if len(hr) < PEAK_BACK_S + PEAK_S:
        return None
    jump = np.concatenate(([0], np.cumsum(~(np.abs(np.diff(hr, prepend=np.nan)) <= PEAK_MAX_STEP))))     # Lücke zählt als Sprung
    c = np.concatenate(([0.0], np.cumsum(np.nan_to_num(hr))))
    e = np.arange(PEAK_BACK_S + PEAK_S, len(hr) + 1)
    ok = jump[e] == jump[e - PEAK_BACK_S - PEAK_S]
    return float(((c[e] - c[e - PEAK_S]) / PEAK_S)[ok].max()) if ok.any() else None


def is_hot(indoor: bool, average_temp) -> bool:
    return not indoor and average_temp is not None and average_temp > HOT_C


def smooth(days, raw, weight, tau=TAU_DAYS):
    """Rohstand nach jeder Fahrt und Summe der Gewichte; Fahrten zeitlich aufsteigend."""
    level, mass, num, den = [], [], 0.0, 0.0
    for i, (d, e, w) in enumerate(zip(days, raw, weight)):
        k = math.exp(-(d - days[i - 1]) / tau) if i else 1.0
        num, den = num * k + w * e, den * k + w
        level.append(num / den if den > 0 else math.nan)
        mass.append(den)
    return np.array(level), np.array(mass)


def history(days, raw, weight) -> list[Level]:
    """Gezeigter Verlauf: nur Stände mit genug Gewicht. Fehlt es, bleibt der letzte Stand stehen."""
    level, mass = smooth(days, raw, weight)
    return [Level(int(d), OFFSET + SLOPE * e, m) for d, e, m in zip(days, level, mass) if m >= MIN_MASS]
