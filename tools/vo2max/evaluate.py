"""Verfahrensvergleich, Prüfung in zeitlichen Blöcken und Kalibrierung gegen die Garmin-Referenz.

Aufruf: python evaluate.py <arbeitsordner> <ergebnisordner> <Beginn des zurückgehaltenen Blocks> [Datum Gerätewechsel]
  Daten als JJJJ-MM-TT. Der Gerätewechsel trennt nur den Vergleich drinnen/draußen.
Erwartet: <arbeitsordner>/labels.parquet (reference.py) und icu/streams (icu_fetch.py).
Ergebnis: ergebnis.json und Reihen als CSV; Diagramme und Bericht macht report.py daraus.

Gleiche Eingaben. Garmins Wert hängt an der HFmax und dem Gewicht, die dort gerade hinterlegt waren. Verglichen und
kalibriert wird deshalb mit genau diesen Angaben (Eingabe G). So geht nur das Rechenverfahren in die Eichung ein und
kein Fehler in Garmins Profil. Die App rechnet mit HFmax und Gewicht aus intervals.icu (Eingabe I).

Keine Schätzung nutzt spätere Daten: Die Eichung entsteht jeweils nur aus Werten vor dem Stichtag, geprüft wird
3, 6 und 12 Monate später ohne Nachkalibrierung.
"""
import json
import math
import sys
from concurrent.futures import ProcessPoolExecutor
from pathlib import Path

import numpy as np
import pandas as pd

import features
import method
import rides

HORIZONS = {3: 91, 6: 182, 12: 365}
HALF_WIDTH, MIN_TRAIN = 30, 140                # Prüffenster ± Tage, Mindestzahl Garmin-Werte vor dem ersten Stichtag
CHOSEN = "Ruhepunkt-Gerade je Fahrt, 14 Tage"
FROZEN, MEAN, MEAN12 = "letzter Garmin-Wert", "Mittel aller Garmin-Werte", "Mittel der letzten 12 Monate"


def vo2(p, kg):
    return (12.35 * p + 300.0) / kg


# ---------------------------------------------------------------- je Fahrt

def one_ride(job):
    """Kennwerte einer Fahrt unter beiden Eingaben: I = Betrieb (intervals.icu), G = Garmins damaliges Profil."""
    path, *profiles = job
    r = rides.from_icu(path)
    out = {"I": {}, "G": {}}
    if r is None:
        return out
    w = features.windows(r, method.WINDOW_S, method.STEP_S, method.HR_TAIL_S, method.SMOOTH_S)
    for mode, hm, kg in (("I", *profiles[:2]), ("G", *profiles[2:4])):
        if not (np.isfinite(hm) and np.isfinite(kg)):
            continue
        o, e = out[mode], method.ride_estimate(r.p, r.hr, hm, kg)
        if e:
            o |= dict(raw=e.raw, windows=e.windows, weight=e.weight, hr_share=e.hr_share)
        # Vergleichsverfahren auf denselben gleichmäßigen Fenstern, für Regressionen ab 55 % HFmax
        ok = (w["t"] >= method.SKIP_S) & (w["p"] > method.MIN_POWER_W) & (w["p_sd"] <= .1 * w["p"]) & \
             (np.abs(w["p_half"]) <= .1 * w["p"]) & (w["hr_tail"] >= .55 * hm) & (w["hr_tail"] <= hm)
        x, y = w["hr_tail"][ok], vo2(w["p"][ok], kg)
        hi = x >= method.MIN_HR_SHARE * hm
        if hi.any():
            f = 100 * x[hi] / hm
            o["swain"] = float(np.median(y[hi] / ((f - 37) / 64)))
        if len(x):
            o["sums"] = [float(v) for v in (x.mean(), y.mean(), (x * x).mean(), (y * y).mean(), (x * y).mean())] + [min(len(x), 20) / 20]
        if len(x) >= 8 and np.ptp(x) >= 12:
            b, a = np.polyfit(x, y, 1)
            if b > 0:
                o["reg"] = float(a + b * hm)
    out["best5"] = best_5min(r)
    return out


def best_5min(r, s=300):
    """beste 5-min-Leistung: Mittel, Streuung relativ dazu, HF der letzten Minute"""
    p = np.where((r.p >= 0) & (r.p <= method.MAX_W), r.p, np.nan)
    if len(p) < s:
        return None
    c, b = np.concatenate(([0.0], np.cumsum(np.nan_to_num(p)))), np.concatenate(([0], np.cumsum(np.isnan(p))))
    m = np.where(b[s:] - b[:-s] <= .03 * s, (c[s:] - c[:-s]) / s, np.nan)
    if not np.nanmax(m, initial=0) > 0:
        return None
    i = int(np.nanargmax(m))
    tail = r.hr[i + s - 60:i + s]
    return dict(p=float(m[i]), cv=float(np.nanstd(p[i:i + s]) / m[i]), hr=float(np.nanmean(tail)) if np.isfinite(tail).any() else math.nan)


def lever(job):
    """Rohwert einer Fahrt mit HFmax ± 5/min und Gewicht ± 1 kg: wie stark Fehler der Profilwerte durchschlagen"""
    path, hm, kg = job
    r = rides.from_icu(path)
    e = [method.ride_estimate(r.p, r.hr, h, k) if r else None for h, k in ((hm, kg), (hm + 5, kg), (hm - 5, kg), (hm, kg + 1), (hm, kg - 1))]
    return [x.raw if x else np.nan for x in e]


def ride_table(work, L):
    jobs = [(str(work / f"icu/streams/{i}.json.gz"), *v) for i, *v in zip(L.id, L.athlete_max_hr.astype(float), L.icu_weight.astype(float), L.hfmaxG.astype(float), L.wG.astype(float))]
    with ProcessPoolExecutor(8) as ex:
        return list(ex.map(one_ride, jobs, chunksize=8))


# ---------------------------------------------------------------- Zeitreihen

def pooled(days, sums, hr_max, tau, inverse=False):
    """Regression über mehrere Fahrten: Momente je Fahrt, Gewicht × exp(-Alter/tau)"""
    s, sw, out = np.zeros(5), 0.0, []
    for i, (d, q, h) in enumerate(zip(days, sums, hr_max)):
        k = math.exp(-(d - days[i - 1]) / tau) if i else 1.0
        s, sw = s * k + np.array(q[:5]) * q[5], sw * k + q[5]
        mx, my, vx, vy, c = s[0] / sw, s[1] / sw, s[2] / sw - (s[0] / sw) ** 2, s[3] / sw - (s[1] / sw) ** 2, s[4] / sw - s[0] * s[1] / sw ** 2
        slope = (vy / c if c > 0 else np.nan) if inverse else (c / vx if vx > 0 else np.nan)
        out.append(my + slope * (h - mx) if sw >= 2 else np.nan)
    return np.array(out)


def candidates(L, T, mode):
    """Name -> (Zeile der Fahrt in L, Wert nach der Fahrt); Rohwerte vor der Eichung. Fahrten ohne Garmin-HFmax fehlen bei G."""
    day, hot, T = L.day.values, L.hot.values, [t[mode] for t in T]
    hm = L[{"I": "athlete_max_hr", "G": "hfmaxG"}[mode]].astype(float).values
    res = {}

    def add(name, idx, level):
        level = np.asarray(level, float)
        ok = np.isfinite(level)
        res[name] = (np.asarray(idx)[ok], level[ok])

    def simple(key, tau):
        idx = np.array([i for i, t in enumerate(T) if key in t and not hot[i]])
        v = [T[i][key] for i in idx]
        return idx, method.smooth(day[idx], v, np.ones(len(v)), tau)[0]

    idx = np.array([i for i, t in enumerate(T) if "raw" in t and not hot[i]])
    add(CHOSEN, idx, method.smooth(day[idx], [T[i]["raw"] for i in idx], [T[i]["weight"] for i in idx])[0])
    add("Ein Punkt über %HFmax (Swain), 14 Tage", *simple("swain", 14))
    add("Regression je Fahrt, 28 Tage", *simple("reg", 28))
    idx = np.array([i for i, t in enumerate(T) if "sums" in t and not hot[i]])
    sums = [T[i]["sums"] for i in idx]
    add("Regression über Fahrten, 28 Tage", idx, pooled(day[idx], sums, hm[idx], 28))
    add("Regression über Fahrten, 60 Tage", idx, pooled(day[idx], sums, hm[idx], 60))
    add("Regression über Fahrten (HF auf VO2), 60 Tage", idx, pooled(day[idx], sums, hm[idx], 60, inverse=True))
    return res


def pair(L, day, series, max_age=60):
    """je Garmin-Wert der Stand der Reihe einschließlich derselben Fahrt, nie einer späteren (L ist nach Beginn sortiert)"""
    pos, v = series
    ref = L[L.g.notna()][["day", "date", "g", "hfmaxG", "indoor"]].copy()
    i = np.searchsorted(pos, ref.index.values, side="right") - 1
    last = np.maximum(i, 0)
    ref["e"] = np.where((i >= 0) & (ref.day.values - day[pos[last]] <= max_age), v[last], np.nan)
    return ref.dropna(subset=["e"])


# ---------------------------------------------------------------- Prüfungen

def fit_line(r):
    b, a = np.polyfit(r.e, r.g, 1)
    return float(a), float(b)


def rolling_origin(r, last, use_line=True):
    """monatliche Stichtage; Kalibrierung nur davor, Prüfung im Fenster um Stichtag + Horizont"""
    rows, day = [], r.date
    for t0 in pd.date_range(day.min(), last, freq="MS"):
        tr = r[day < t0]
        if len(tr) < MIN_TRAIN:
            continue
        a, b = fit_line(tr) if use_line else (float((tr.g - tr.e).mean()), 1.0)
        for months, h in HORIZONS.items():
            c = t0 + pd.Timedelta(days=h)
            te = r[(day >= max(c - pd.Timedelta(days=HALF_WIDTH), t0)) & (day < c + pd.Timedelta(days=HALF_WIDTH)) & (day < last)]
            if len(te) < 5:
                continue
            d = a + b * te.e - te.g
            year = tr[tr.date >= t0 - pd.Timedelta(days=365)].g.mean()
            rows.append({"t0": t0, "monate": months, "n": len(te), "verfahren": d.abs().mean(), "bias": d.mean(),
                         FROZEN: (tr.g.iloc[-1] - te.g).abs().mean(), MEAN: (tr.g.mean() - te.g).abs().mean(), MEAN12: (year - te.g).abs().mean()})
    return pd.DataFrame(rows)


def change_28(r, scale):
    """4-Wochen-Änderung: Garmin gegen Schätzung, je Tag mit Garmin-Wert. Nur Paare mit gleicher HFmax bei Garmin:
    Ein Wechsel im Profil verschiebt beide Reihen und täuscht Übereinstimmung vor."""
    q, rows = r.groupby("day")[["g", "e", "hfmaxG"]].last(), []
    days = q.index.values
    for d in days:
        near = days[(np.abs(days - d - 28) <= 7) & (q.hfmaxG.values == q.hfmaxG[d])]
        if len(near):
            z = near[np.argmin(np.abs(near - d - 28))]
            rows.append((d, q.g[z] - q.g[d], scale * (q.e[z] - q.e[d])))
    return pd.DataFrame(rows, columns=["day", "garmin", "app"])


def stats(d):
    return dict(n=int(len(d)), mae=float(d.abs().mean()), bias=float(d.mean()), sd=float(d.std()))


def main(work, out, holdout, devices=None):
    work, out, hold = Path(work), Path(out), pd.Timestamp(holdout)
    change = pd.Timestamp(devices or holdout)
    out.mkdir(parents=True, exist_ok=True)
    L = pd.read_parquet(work / "labels.parquet").sort_values("t0").reset_index(drop=True)
    L["date"] = pd.to_datetime(L.d).dt.normalize()
    L["day"] = (L.date - pd.Timestamp("1970-01-01")).dt.days
    temp = L.average_temp.fillna(L.temp_mean)
    L["hot"] = [method.is_hot(bool(i), None if pd.isna(t) else float(t)) for i, t in zip(L.indoor, temp)]
    T = ride_table(work, L)
    known, day = L[L.g.notna() & L.hfmaxG.notna()], L.day.values    # Garmin-Werte, deren Eingaben bekannt sind
    P = {n: pair(known, day, x) for n, x in candidates(L, T, "G").items()}
    common = sorted(set.intersection(*(set(p.index) for p in P.values())))      # alle Verfahren auf denselben Werten
    dev = {n: p.loc[common][lambda x: x.date < hold] for n, p in P.items()}
    res = {"stichtag_block": holdout, "geraetewechsel": str(change.date()), "fahrten": len(L), "garmin_werte": int(L.g.notna().sum()),
           "garmin_werte_mit_profil": len(known), "gemeinsame_werte": len(common), "verfahren_version": method.VERSION}

    # 1) Entwicklungsdaten: 3, 6, 12 Monate nach dem Stichtag
    rows = []
    for name, p in dev.items():
        for art, line in (("Gerade", True), ("Versatz", False)):
            ro = rolling_origin(p, hold, line)
            row = {"verfahren": name, "kalibrierung": art, "r": float(np.corrcoef(p.e, p.g)[0, 1])}
            for m, z in ro.groupby("monate"):
                row |= {f"mae{m}": float(z.verfahren.mean()), f"bias{m}": float(z.bias.mean()), f"stichtage{m}": len(z)}
            rows.append(row)
            if name == CHOSEN and line:
                res["rolling"] = json.loads(ro.assign(t0=ro.t0.astype(str)).to_json(orient="records"))
                res["trivial"] = {k: {str(m): float(z[k].mean()) for m, z in ro.groupby("monate")} for k in (FROZEN, MEAN, MEAN12)}
    res["vergleich"] = rows

    # 2) 4-Wochen-Änderung
    c = change_28(dev[CHOSEN], fit_line(dev[CHOSEN])[1])
    big = c.garmin.abs() >= 1.5
    res["vier_wochen"] = dict(r=float(np.corrcoef(c.garmin, c.app)[0, 1]), mae=float((c.app - c.garmin).abs().mean()), mae_ohne_aenderung=float(c.garmin.abs().mean()),
                              richtung=float((np.sign(c.app[big]) == np.sign(c.garmin[big])).mean()), n=len(c), n_gross=int(big.sum()))
    c.to_csv(out / "vier_wochen.csv", index=False)

    # 3) zurückgehaltener Block, Eichung nur aus Werten davor
    ho, before = {}, dev[CHOSEN]
    for name, p in P.items():
        a, k = fit_line(dev[name])
        z = p.loc[common][lambda x: x.date >= hold]
        ho[name] = stats(a + k * z.e - z.g) | {"a": a, "b": k}
    for name, v in ((FROZEN, before.g.iloc[-1]), (MEAN, before.g.mean()), (MEAN12, before[before.date >= hold - pd.Timedelta(days=365)].g.mean())):
        ho[name] = stats(v - z.g)
    res["zurueckgehalten"] = ho

    # 4) endgültige Eichung aus allen Werten; die App nutzt gerundete Zahlen (method.OFFSET, method.SLOPE)
    full = P[CHOSEN]
    a, k = fit_line(full)
    rest = method.OFFSET + method.SLOPE * full.e - full.g
    mean = full.groupby("hfmaxG")[["e", "g"]].transform("mean")     # Anstieg nur aus Änderungen bei gleicher HFmax
    de, dg = full.e - mean.e, full.g - mean.g
    rng, months = np.random.default_rng(1), [x for _, x in full.groupby(full.date.dt.to_period("M"))]
    boot = np.array([fit_line(pd.concat([months[i] for i in rng.integers(0, len(months), len(months))])) for _ in range(300)])
    res["kalibrierung"] = dict(offset=a, anstieg=k, app_offset=method.OFFSET, app_anstieg=method.SLOPE, offset_bei_app_anstieg=float((full.g - method.SLOPE * full.e).mean()),
                               anstieg_95=[float(v) for v in np.percentile(boot[:, 1], [2.5, 97.5])], anstieg_gleiche_hfmax=float((de * dg).sum() / (de * de).sum()), gleiche_eingaben=stats(rest))

    # 5) Höhe in der App: Eingaben aus intervals.icu gegen die damalige Anzeige bei Garmin
    level = candidates(L, T, "I")[CHOSEN]
    app = pair(L, day, level).join(L.athlete_max_hr.astype(float))
    app["d"] = method.OFFSET + method.SLOPE * app.e - app.g
    app["profil"] = app.hfmaxG - app.athlete_max_hr
    same = app[app.profil.abs() < .5]
    res["hoehe"] = dict(alle=stats(app.d), je_hfmax=[dict(hfmax=float(h), **stats(z.d)) for h, z in app.dropna(subset=["hfmaxG"]).groupby("hfmaxG")],
                        gleiche_hfmax=stats(same.d) | dict(von=str(same.date.min().date()), bis=str(same.date.max().date())) if len(same) > 1 else None,
                        streuung_abschnitte=float(rest.groupby((full.hfmaxG != full.hfmaxG.shift()).cumsum()).agg(["mean", "size"]).query("size >= 4")["mean"].std()))
    # unabhängige Probe ohne Garmin und ohne HFmax: nahezu maximale, gleichmäßige 5 Minuten (Sitko u. a. 2022)
    res["probe_5min"] = []
    for i, t in enumerate(T):
        b5, hm, kg = t.get("best5"), float(L.athlete_max_hr[i]), float(L.icu_weight[i])
        j = int(np.searchsorted(level[0], i, side="right")) - 1
        if b5 and b5["cv"] <= .1 and b5["hr"] >= .95 * hm and j >= 0:
            res["probe_5min"].append(dict(datum=str(L.date[i].date()), watt=b5["p"], w_kg=b5["p"] / kg, hf_anteil=b5["hr"] / hm, sitko=16.6 + 8.87 * b5["p"] / kg, app=float(method.OFFSET + method.SLOPE * level[1][j])))

    # 6) draußen gegen drinnen: Abweichung vom Median der Innenfahrten ± 28 Tage
    I = pd.DataFrame([dict(i=i, raw=t["I"]["raw"]) for i, t in enumerate(T) if "raw" in t["I"]]).set_index("i").join(L[["day", "date", "indoor", "hot"]])
    I["temp"] = temp
    ind = I[I.indoor.astype(bool)]
    o = I[~I.indoor.astype(bool)].copy()
    o["diff"] = [ind.raw[(ind.day - d).abs() <= 28].median() if ((ind.day - d).abs() <= 28).sum() >= 4 else np.nan for d in o.day]
    o["diff"] = o.raw - o["diff"]
    o = o.dropna(subset=["diff"])
    res["draussen"] = {n: dict(n=len(z), mittel=float(z["diff"].mean()), se=float(z["diff"].std() / math.sqrt(max(len(z), 1)))) for n, z in (
        ("bis 25 °C, frühere Geräte", o[~o.hot & (o.date < change)]), ("über 25 °C, frühere Geräte", o[o.hot & (o.date < change)]),
        ("bis 25 °C, heutige Geräte", o[~o.hot & (o.date >= change)]), ("über 25 °C, heutige Geräte", o[o.hot & (o.date >= change)]))}
    o[["date", "temp", "diff"]].to_csv(out / "draussen.csv", index=False)

    # 7) Hebel der Profilwerte auf die Anzeige
    with ProcessPoolExecutor(8) as ex:
        v = np.array(list(ex.map(lever, [(str(work / f"icu/streams/{i}.json.gz"), float(h), float(k)) for i, h, k in zip(L.id, L.athlete_max_hr, L.icu_weight)], chunksize=8)))
    d = method.SLOPE * np.nanmedian(v[:, 1:] - v[:, :1], axis=0)
    res["hebel"] = {"HFmax +5/min": float(d[0]), "HFmax -5/min": float(d[1]), "Gewicht +1 kg": float(d[2]), "Gewicht -1 kg": float(d[3])}

    # Reihen für den Bericht: Stand der App nach jeder Fahrt; dasselbe Verfahren mit Garmins Eingaben, geeicht nur vor dem Block
    idx = [i for i, t in enumerate(T) if "raw" in t["I"] and not L.hot[i]]
    lev, mass = method.smooth(L.day.values[idx], [T[i]["I"]["raw"] for i in idx], [T[i]["I"]["weight"] for i in idx])
    row = L.loc[idx, ["date", "g", "hfmaxG", "athlete_max_hr"]].assign(raw=[T[i]["I"]["raw"] for i in idx], gewicht=[T[i]["I"]["weight"] for i in idx], stand_roh=lev, summe_gewichte=mass)
    row["app"] = method.OFFSET + method.SLOPE * row.stand_roh
    row.to_csv(out / "reihe.csv", index=False)
    full.assign(schaetzung=ho[CHOSEN]["a"] + ho[CHOSEN]["b"] * full.e)[["date", "g", "hfmaxG", "e", "schaetzung"]].to_csv(out / "gleiche_eingaben.csv", index=False)
    L[["date", "g", "hfmaxG", "wG", "icu_weight"]][L.g.notna()].to_csv(out / "garmin_referenz.csv", index=False)
    res["auswertbar"] = dict(fahrten=len(L), mit_schaetzung=sum("raw" in t["I"] for t in T), hitze=int(sum(L.hot[i] for i, t in enumerate(T) if "raw" in t["I"])))
    (out / "ergebnis.json").write_text(json.dumps(res, ensure_ascii=False, indent=1), encoding="utf-8")

    print(pd.DataFrame(rows)[["verfahren", "kalibrierung", "r", "mae3", "mae6", "mae12"]].round(2).to_string(index=False))
    print("trivial:", {k: {m: round(v, 2) for m, v in x.items()} for k, x in res["trivial"].items()})
    print("4 Wochen:", {k: round(v, 2) for k, v in res["vier_wochen"].items()})
    print("zurückgehaltener Block:"); print(pd.DataFrame(ho).T.round(2).to_string())
    print("Kalibrierung:", json.dumps(res["kalibrierung"], ensure_ascii=False))
    print("Höhe, App − Garmin-Anzeige:", json.dumps({k: v for k, v in res["hoehe"].items() if k != "je_hfmax"}, ensure_ascii=False))
    print("5-min-Probe:", json.dumps(res["probe_5min"], ensure_ascii=False))
    print("draußen − drinnen:", {k: f"{v['mittel']:+.2f} ± {v['se']:.2f} (n={v['n']})" for k, v in res["draussen"].items()})
    print("Hebel auf die Anzeige:", {k: round(v, 2) for k, v in res["hebel"].items()})
    print("auswertbar:", res["auswertbar"])


if __name__ == "__main__":
    main(*sys.argv[1:5])
