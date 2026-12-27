"""Gegenprobe: fitlite gegen das offizielle garmin-fit-sdk.

Aufruf: python check_fitlite.py <datei.fit> [weitere ...]
Vergleicht Zeitstempel, Herzfrequenz, Leistung und Trittfrequenz aller Datensätze (record) Wert für Wert.
"""
import sys

from garmin_fit_sdk import Decoder, Stream

import fitlite


def compare(path):
    dec = Decoder(Stream.from_file(path))
    msgs, errors = dec.read(apply_scale_and_offset=False, convert_datetimes_to_dates=False,
                            convert_types_to_strings=False, expand_sub_fields=False,
                            expand_components=False, merge_heart_rates=False)
    ref = msgs.get("record_mesgs", [])
    with open(path, "rb") as f:
        own = fitlite.read(f.read(), {20})[20]
    if len(ref) != len(own):
        return f"Anzahl verschieden: SDK {len(ref)}, fitlite {len(own)}"
    names = {253: "timestamp", 3: "heart_rate", 7: "power", 4: "cadence"}
    diff = {n: 0 for n in names.values()}
    for r, o in zip(ref, own):
        for num, name in names.items():
            if r.get(name) != o.get(num):
                diff[name] += 1
    return f"{len(ref)} Datensätze, Abweichungen {diff}" + (f", SDK-Meldungen {len(errors)}" if errors else "")


if __name__ == "__main__":
    for p in sys.argv[1:]:
        print(compare(p))
