"""Schmaler FIT-Leser: liest nur die gewünschten Nachrichtennummern, dafür schnell.

Unterstützt Kopf- und Datennachrichten, beide Byte-Reihenfolgen, Entwicklerfelder (werden übersprungen)
und komprimierte Zeitstempel. Rohwerte ohne Skalierung; ungültige Werte (FIT-"invalid") werden None.
Gegenprobe gegen das offizielle garmin-fit-sdk: siehe check_fitlite.py.
"""
from __future__ import annotations

import struct

FIT_EPOCH = 631065600  # 1989-12-31T00:00:00Z in Unix-Sekunden

# Basistyp (untere 5 Bit) -> (Größe, struct-Zeichen, "ungültig"-Wert)
_BASE = {
    0x00: (1, "B", 0xFF), 0x01: (1, "b", 0x7F), 0x02: (1, "B", 0xFF),
    0x03: (2, "h", 0x7FFF), 0x04: (2, "H", 0xFFFF),
    0x05: (4, "i", 0x7FFFFFFF), 0x06: (4, "I", 0xFFFFFFFF),
    0x07: (1, "s", None), 0x08: (4, "f", None), 0x09: (8, "d", None),
    0x0A: (1, "B", 0x00), 0x0B: (2, "H", 0x0000), 0x0C: (4, "I", 0x00000000),
    0x0D: (1, "B", 0xFF), 0x0E: (8, "q", 0x7FFFFFFFFFFFFFFF),
    0x0F: (8, "Q", 0xFFFFFFFFFFFFFFFF), 0x10: (8, "Q", 0),
}


class FitError(Exception):
    """Datei ist keine lesbare FIT-Datei."""


def _compile(fields, endian):
    """Aus der Felddefinition ein struct-Format bauen; je Feld (Nummer, Anzahl, ungültig, Text?)."""
    fmt, meta = [endian], []
    for num, size, base in fields:
        bsize, ch, invalid = _BASE.get(base & 0x1F, (1, "B", None))
        if ch == "s" or size % bsize:
            fmt.append(f"{size}s")
            meta.append((num, 1, None, True))
        else:
            n = size // bsize
            fmt.append(f"{n}{ch}")
            meta.append((num, n, invalid, False))
    return struct.Struct("".join(fmt)), meta


def read(data: bytes, wanted: set[int], first_only: bool = False):
    """Liefert {Nachrichtennummer: [ {Feldnummer: Wert} ]}. Felder mit mehreren Elementen werden Tupel.

    Der Schlüssel 253 (timestamp) wird bei komprimierten Zeitstempeln ergänzt.
    """
    if len(data) < 14:
        raise FitError("zu kurz")
    out: dict[int, list[dict]] = {m: [] for m in wanted}
    base = 0
    while base + 12 <= len(data):           # verkettete FIT-Dateien nacheinander lesen
        hsize = data[base]
        if hsize < 12 or data[base + 8:base + 12] != b".FIT":
            if base == 0:
                raise FitError("keine FIT-Kennung")
            break
        dsize = struct.unpack_from("<I", data, base + 4)[0]
        pos, end = base + hsize, min(base + hsize + dsize, len(data))
        defs: dict[int, tuple] = {}
        last_ts = 0
        while pos < end:
            head = data[pos]
            pos += 1
            if head & 0x80:                 # komprimierter Zeitstempel
                local, offset = (head >> 5) & 0x03, head & 0x1F
                last_ts += (offset - (last_ts & 0x1F)) & 0x1F
                comp = last_ts
            elif head & 0x40:               # Definition
                local = head & 0x0F
                if pos + 5 > end:
                    break
                endian = ">" if data[pos + 1] else "<"
                gnum = struct.unpack_from(endian + "H", data, pos + 2)[0]
                n = data[pos + 4]
                pos += 5
                fields = [(data[pos + 3 * i], data[pos + 3 * i + 1], data[pos + 3 * i + 2]) for i in range(n)]
                pos += 3 * n
                dev = 0
                if head & 0x20:
                    nd = data[pos]
                    pos += 1
                    dev = sum(data[pos + 3 * i + 1] for i in range(nd))
                    pos += 3 * nd
                st, meta = _compile(fields, endian)
                has_ts = any(f[0] == 253 for f in fields)
                defs[local] = (gnum, st, meta, dev, has_ts)
                continue
            else:
                local, comp = head & 0x0F, None
            d = defs.get(local)
            if d is None:
                raise FitError("Datennachricht ohne Definition")
            gnum, st, meta, dev, has_ts = d
            if pos + st.size > end:
                break                       # abgeschnittene Datei: bis hierher verwenden
            if gnum in out or has_ts:
                vals = st.unpack_from(data, pos)
                rec, i = {}, 0
                for num, cnt, invalid, text in meta:
                    if text:
                        rec[num] = vals[i]
                        i += 1
                    elif cnt == 1:
                        v = vals[i]
                        i += 1
                        rec[num] = None if v == invalid else v
                    else:
                        part = vals[i:i + cnt]
                        i += cnt
                        rec[num] = tuple(None if v == invalid else v for v in part)
                ts = rec.get(253)
                if isinstance(ts, int):
                    last_ts = ts
                elif comp is not None:
                    rec[253] = comp
                if gnum in out:
                    out[gnum].append(rec)
                    if first_only:
                        return out
            pos += st.size + dev
        base += hsize + dsize + 2
    return out
