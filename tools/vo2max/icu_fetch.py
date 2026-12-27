"""Daten aus intervals.icu holen (nur GET) und lokal zwischenspeichern.

Der API-Schlüssel kommt ausschließlich aus der Umgebungsvariablen ICU_KEY und wird nie ausgegeben oder
gespeichert. Aufruf:
  python icu_fetch.py <ordner> probe
  python icu_fetch.py <ordner> lists <von JJJJ-MM-TT> <bis JJJJ-MM-TT>
  python icu_fetch.py <ordner> streams [höchstzahl]
  python icu_fetch.py <ordner> rawhr              ungekappter Puls der Fahrten, die an die HFmax stoßen
Bereits vorhandene Streams werden nicht noch einmal geholt.
"""
import base64
import gzip
import json
import os
import sys
import time
import threading
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import requests

BASE = "https://intervals.icu/api/v1"
RIDES = ("Ride", "VirtualRide", "GravelRide", "MountainBikeRide", "TrackRide", "Cyclocross")
TYPES = "time,watts,heartrate,cadence,velocity_smooth,altitude,temp"
MIN_GAP_S = 0.16            # höchstens gut 6 Anfragen je Sekunde (Grenze der API: 10/s je IP)


class Client:
    def __init__(self):
        key = os.environ["ICU_KEY"]
        self.h = {"Authorization": "Basic " + base64.b64encode(f"API_KEY:{key}".encode()).decode(),
                  "Accept": "application/json", "User-Agent": "readiness-vo2max/1.0"}
        self.lock, self.next = threading.Lock(), 0.0
        self.local = threading.local()

    def get(self, path, **params):
        for attempt in range(4):
            with self.lock:
                wait = self.next - time.monotonic()
                self.next = max(self.next, time.monotonic()) + MIN_GAP_S
            if wait > 0:
                time.sleep(wait)
            if not hasattr(self.local, "s"):
                self.local.s = requests.Session()
            r = self.local.s.get(BASE + path, headers=self.h, params=params, timeout=60)
            if r.status_code == 429 or r.status_code >= 500:
                time.sleep(float(r.headers.get("Retry-After", 5 * (attempt + 1))))
                continue
            return r
        return r


def save(path, obj):
    tmp = path.with_suffix(".tmp")
    with gzip.open(tmp, "wt", encoding="utf-8") as f:
        json.dump(obj, f)
    tmp.replace(path)


def load(path):
    with gzip.open(path, "rt", encoding="utf-8") as f:
        return json.load(f)


def main():
    out, cmd = Path(sys.argv[1]), sys.argv[2]
    (out / "streams").mkdir(parents=True, exist_ok=True)
    c = Client()
    if cmd == "probe":
        r = c.get("/athlete/0")
        print("HTTP", r.status_code)
        return
    if cmd == "lists":
        oldest, newest = sys.argv[3], sys.argv[4]
        for name, path, params in (
            ("athlete", "/athlete/0", {}),
            ("sport_settings", "/athlete/0/sport-settings", {}),
            ("wellness", "/athlete/0/wellness", dict(oldest=oldest, newest=newest)),
            ("activities", "/athlete/0/activities", dict(oldest=oldest, newest=newest)),
        ):
            r = c.get(path, **params)
            r.raise_for_status()
            d = r.json()
            save(out / f"{name}.json.gz", d)
            print(name, len(d) if isinstance(d, list) else "Objekt")
        return
    if cmd in ("streams", "rawhr"):
        limit = int(sys.argv[3]) if len(sys.argv) > 3 else 10 ** 9
        folder, types = out / cmd, TYPES if cmd == "streams" else "time,raw_heartrate"
        folder.mkdir(exist_ok=True)
        # intervals.icu kappt den Puls an der hinterlegten HFmax; dieselbe Auswahl trifft die App
        todo = [a["id"] for a in load(out / "activities.json.gz") if a.get("type") in RIDES
                and (cmd == "streams" or (a.get("max_heartrate") or 0) >= (a.get("athlete_max_hr") or 1000) - 1)
                and not (folder / f"{a['id']}.json.gz").exists()][:limit]
        print("zu holen:", len(todo))
        res = {}

        def one(aid):
            r = c.get(f"/activity/{aid}/streams.json", types=types)
            if r.status_code == 200:
                save(folder / f"{aid}.json.gz", r.json())
            return r.status_code

        t0 = time.time()
        with ThreadPoolExecutor(6) as ex:
            for code in ex.map(one, todo):
                res[code] = res.get(code, 0) + 1
        print("Antworten:", res, f"in {time.time() - t0:.0f} s")


if __name__ == "__main__":
    main()
