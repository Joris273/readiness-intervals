"""Referenztabelle: jede Radfahrt aus intervals.icu mit dem Garmin-Wert derselben Fahrt und Garmins damaligem Profil.

Aufruf: python reference.py <Garmin-Exportordner> <arbeitsordner>
Erwartet im Arbeitsordner: garmin/activities.parquet (extract_fit.py), icu/activities.json.gz (icu_fetch.py).
Ergebnis: <arbeitsordner>/labels.parquet

Garmin-Wert je Fahrt (Spalte g), in dieser Reihenfolge:
  fit  Message 140, Feld 7 (ungerundet, ×3,5/65536), nur wenn Garmin aus DIESER Fahrt neu geschätzt hat (Feld 29 > 0)
  act  ActivityVo2Max*.json aus DI-Connect-Metrics (ganzzahlig)
Garmins HFmax (hfmaxG) stammt aus time_in_zone.max_heart_rate der umliegenden Radfahrten. Wo sie sich nicht eindeutig
ergibt, bleibt sie leer; bekannte Zeiträume ergänzt hfmax_ergaenzung.json: [["JJJJ-MM-TT", "JJJJ-MM-TT", HFmax], …].
"""
import gzip
import json
import sys
from pathlib import Path

import numpy as np
import pandas as pd

FIT_EPOCH = 631065600
RIDES = ["Ride", "VirtualRide", "GravelRide", "MountainBikeRide"]      # ohne E-Bike
SCALE_140 = 3.5 / 65536
MATCH_S = 120                                                           # Startzeiten dürfen so weit auseinanderliegen
CYCLING = 2


def nearest(base, other, cols):
    o = other.sort_values("t0").rename(columns={"t0": "t_o"})
    r = pd.merge_asof(base[["id", "t0"]].sort_values("t0"), o[["t_o"] + cols], left_on="t0", right_on="t_o",
                      direction="nearest", tolerance=MATCH_S)
    return r.drop(columns=["t0", "t_o"])


def garmin_values(export: Path):
    """ActivityVo2Max über activityId an die Startzeit der Aktivität hängen."""
    acts = []
    for f in sorted(export.rglob("DI-Connect-Fitness/*summarizedActivities.json")):
        for block in json.loads(f.read_text(encoding="utf-8")):
            acts += block["summarizedActivitiesExport"]
    acts = pd.DataFrame(acts)
    acts["t0"] = (acts.beginTimestamp / 1000).round().astype("int64")
    vals = []
    for f in sorted(export.rglob("DI-Connect-Metrics/ActivityVo2Max*.json")):
        vals += json.loads(f.read_text(encoding="utf-8"))
    vals = pd.DataFrame(vals).drop_duplicates("activityId")
    vals = vals[vals["sport"].str.contains("CYCL", case=False, na=False)]
    m = acts[["activityId", "t0"]].merge(vals[["activityId", "vo2MaxValue"]], on="activityId")
    return m.rename(columns={"vo2MaxValue": "g_act"})


def weights(export: Path, fit):
    """Garmins Gewicht im Zeitverlauf: FIT-Profil aller Sportarten und Profil-Historie"""
    rows = [fit[fit.up_weight > 30][["t0", "up_weight"]].set_axis(["tw", "w"], axis=1)]
    for f in export.rglob("DI-Connect-Wellness/*userBioMetrics.json"):
        e = [(x["metaData"]["calendarDate"][:10], x["weight"]["weight"] / 1000) for x in json.loads(f.read_text(encoding="utf-8"))
             if isinstance(x.get("weight"), dict) and x["weight"].get("weight")]
        if e:
            days = pd.to_datetime([d for d, _ in e])
            rows.append(pd.DataFrame(dict(tw=(days - pd.Timestamp("1970-01-01")).total_seconds().astype("int64") + 43200, w=[w for _, w in e])))
    return pd.concat(rows).sort_values("tw")


def main(export, work):
    export, work = Path(export), Path(work)
    with gzip.open(work / "icu/activities.json.gz", "rt", encoding="utf-8") as f:
        A = pd.DataFrame(json.load(f))
    A = A[A.type.isin(RIDES) & A.icu_average_watts.notna() & A.average_heartrate.notna()].copy()
    A["t0"] = (pd.to_datetime(A.start_date, utc=True) - pd.Timestamp("1970-01-01", tz="UTC")).dt.total_seconds().astype("int64")
    A["d"] = pd.to_datetime(A.start_date_local)

    fit = pd.read_parquet(work / "garmin/activities.parquet")
    fit = fit[fit["error"].isna()].copy()
    fit["t0"] = (fit.start.fillna(fit.first_t - FIT_EPOCH).fillna(fit.created) + FIT_EPOCH)
    fit = fit[fit.t0.notna()].astype({"t0": "int64"}).sort_values("t0")
    ride = fit[(fit["sport"] == CYCLING) & (fit.n_p.fillna(0) > 300) & (fit.n_hr.fillna(0) > 300)].copy()
    m = ride.m140_json.map(lambda s: json.loads(s)[0] if isinstance(s, str) else {})
    ride["g_fit"] = [d["7"] * SCALE_140 if d.get("7") and d.get("29") else np.nan for d in m]

    L = A.merge(nearest(A, garmin_values(export), ["g_act"]), on="id", how="left") \
         .merge(nearest(A, ride, ["g_fit", "temp_mean"]), on="id", how="left").sort_values("t0").reset_index(drop=True)
    L["g"] = L.g_fit.fillna(L.g_act)
    L["g_src"] = np.where(L.g_fit.notna(), "fit", np.where(L.g_act.notna(), "act", None))

    own = fit[(fit.manufacturer == 1) & (fit["sport"] == CYCLING) & fit.tz_hrmax.notna()][["t0", "tz_hrmax"]]
    back = pd.merge_asof(L[["t0"]], own.set_axis(["tb", "h"], axis=1), left_on="t0", right_on="tb", direction="backward")
    fwd = pd.merge_asof(L[["t0"]], own.set_axis(["tb", "h"], axis=1), left_on="t0", right_on="tb", direction="forward")
    near_b, near_f = (L.t0 - back.tb) / 86400 <= 2, (fwd.tb - L.t0) / 86400 <= 1
    L["hfmaxG"] = np.where(back.h == fwd.h, back.h, np.where(near_b, back.h, np.where(near_f, fwd.h, np.nan)))
    extra = work / "hfmax_ergaenzung.json"
    for a, b, v in json.loads(extra.read_text(encoding="utf-8")) if extra.exists() else []:
        L.loc[(L.d >= a) & (L.d < pd.Timestamp(b) + pd.Timedelta(days=1)), "hfmaxG"] = v if v is not None else np.nan
    L["wG"] = pd.merge_asof(L[["t0"]], weights(export, fit), left_on="t0", right_on="tw", direction="backward").w
    L["indoor"] = (L.type == "VirtualRide") | (L.trainer == True)      # noqa: E712 (None möglich)
    cols = ["id", "t0", "d", "type", "indoor", "device_name", "source", "icu_weight", "athlete_max_hr", "g", "g_src", "g_act",
            "g_fit", "hfmaxG", "wG", "temp_mean", "average_temp"]
    L[cols].to_parquet(work / "labels.parquet")
    q = L[L.g.notna()]
    print(f"{len(L)} Radfahrten mit Leistung und HF, {len(q)} mit Garmin-Wert ({int((q.g_src == 'fit').sum())} ungerundet), "
          f"HFmax bekannt bei {int(q.hfmaxG.notna().sum())}, draußen {int((~q.indoor).sum())}")


if __name__ == "__main__":
    main(*sys.argv[1:3])
