"""Diagramme und Bericht aus den Ergebnissen von evaluate.py.

Aufruf: python report.py <ergebnisordner>
Erwartet: ergebnis.json, reihe.csv, gleiche_eingaben.csv, garmin_referenz.csv, vier_wochen.csv, draussen.csv
          optional hfmax.json, hfmax.csv, hfmax_schlaege.csv aus hfmax.py: Abschnitt zur HFmax
          optional befunde.html und befunde_hfmax.html: eigene Erläuterungen, werden unverändert eingefügt
Ergebnis: bild_*.png und Auswertung.html (eine Datei, Bilder eingebettet)

Die Ergebnisse enthalten Gesundheitsdaten und bleiben außerhalb des Repositorys.
"""
import base64
import html
import json
import sys
from pathlib import Path

import matplotlib
matplotlib.use("Agg")
import matplotlib.dates as mdates
import matplotlib.pyplot as plt
import numpy as np
import pandas as pd

INK, MUTED, GRID, BLUE, ORANGE, GRAY, PALE = "#191919", "#666666", "#e7e7e7", "#257de0", "#f47230", "#9aa3ad", "#d3d8de"
CHOSEN = "Ruhepunkt-Gerade je Fahrt, 14 Tage"
TRIVIAL = ("letzter Garmin-Wert", "Mittel aller Garmin-Werte", "Mittel der letzten 12 Monate")
MONTHS = {"3": "3 Monate", "6": "6 Monate", "12": "12 Monate"}
FULL_EFFORT = .975          # Puls am Ende der besten 5 Minuten: ab hier gilt der Versuch als nahezu maximal
HF_BELOW = 16               # Diagramm zur HFmax: gezeigt wird ab so vielen Schlägen darunter
plt.rcParams.update({"font.family": ["Segoe UI", "DejaVu Sans"], "font.size": 11, "text.color": INK, "axes.labelcolor": MUTED, "xtick.color": MUTED, "ytick.color": MUTED,
                     "axes.edgecolor": GRID, "axes.spines.top": False, "axes.spines.right": False, "axes.spines.left": False, "axes.grid": True, "grid.color": GRID,
                     "grid.linewidth": .8, "axes.axisbelow": True, "xtick.major.size": 0, "ytick.major.size": 0, "legend.frameon": False, "figure.dpi": 100, "savefig.dpi": 180})


def de(v, digits=1, sign=False):
    return f"{v:{'+' if sign else ''}.{digits}f}".replace(".", ",").replace("-", "−")


def comma(ax, x=False, y=True):
    fmt = matplotlib.ticker.FuncFormatter(lambda v, _: f"{v:g}".replace(".", ",").replace("-", "−"))
    if x: ax.xaxis.set_major_formatter(fmt)
    if y: ax.yaxis.set_major_formatter(fmt)


def months(ax, every):
    names = ["Jan", "Feb", "Mär", "Apr", "Mai", "Jun", "Jul", "Aug", "Sep", "Okt", "Nov", "Dez"]
    ax.xaxis.set_major_locator(mdates.MonthLocator(interval=every))
    ax.xaxis.set_major_formatter(matplotlib.ticker.FuncFormatter(lambda v, _: (lambda d: f"{names[d.month - 1]}\n{d.year}" if d.month in (1, 7) or every < 3 else names[d.month - 1])(mdates.num2date(v))))


def broken(s, col, gap=45):
    """Linie unterbrechen, wo mehr als gap Tage keine Fahrt lag"""
    s = s.groupby("date")[col].last()
    d = s.index.to_series().diff().dt.days
    for t in d[d > gap].index:
        s.loc[t - pd.Timedelta(days=1)] = np.nan
    return s.sort_index()


def fig_course(R, G, res):
    fig, (ax, b) = plt.subplots(2, 1, figsize=(10, 6), sharex=True, height_ratios=(2.6, 1))
    ax.plot(G.date, G.g, "o", ms=3.6, mfc=ORANGE, mec="white", mew=.4, label="damalige Anzeige bei Garmin")
    s = broken(R, "app")
    ax.plot(s.index, s.values, color=BLUE, lw=2, label="App: HFmax und Gewicht aus Intervals")
    ax.set_ylabel("ml/kg/min"); comma(ax); ax.legend(loc="upper left", ncols=2, borderaxespad=0, bbox_to_anchor=(0, 1.12))
    k = G[G.hfmaxG.notna()]
    b.plot(k.date, k.hfmaxG, "o", ms=3, mfc=ORANGE, mec="none"); b.plot(R.date, R.athlete_max_hr, color=BLUE, lw=2)
    top = k[k.hfmaxG == k.hfmaxG.max()].iloc[-1]
    b.text(top.date + pd.Timedelta(days=12), top.hfmaxG, "Garmin-Profil", va="center", fontsize=9.5, color=MUTED); b.text(R.date.max(), R.athlete_max_hr.iloc[-1] - 1.5, "Intervals", ha="right", va="top", fontsize=9.5, color=MUTED)
    b.set_ylabel("HFmax, 1/min"); b.margins(y=.25); months(b, 3)
    return fig


def fig_errors(res):
    rows = [v for v in res["vergleich"] if v["kalibrierung"] == "Gerade"]
    names = [v["verfahren"] for v in rows] + list(TRIVIAL)
    cols = [(MONTHS[m], [v[f"mae{m}"] for v in rows] + [res["trivial"][k][m] for k in TRIVIAL]) for m in MONTHS]
    cols.append(("Prüfblock", [res["zurueckgehalten"][n]["mae"] for n in names]))
    pos = np.r_[np.arange(len(rows)), len(rows) + .7 + np.arange(len(TRIVIAL))]
    fig, axs = plt.subplots(1, 4, figsize=(10.4, 4.7), sharex=True, sharey=True)
    for ax, (title, v) in zip(axs, cols):
        color = [BLUE if n == CHOSEN else PALE if n in TRIVIAL else GRAY for n in names]
        ax.barh(pos, v, height=.58, color=color)
        for y, x, n in zip(pos, v, names):
            ax.text(x + .15, y, de(x), va="center", fontsize=9.5, color=INK, fontweight="bold" if n == CHOSEN else "normal", bbox=dict(fc="white", ec="none", pad=.6))
        ax.set_title(title, loc="left", fontsize=11.5, color=INK); ax.grid(axis="y", visible=False); ax.set_xlim(0, 10.4); ax.set_xticks([0, 3, 6, 9])
    axs[0].set_yticks(pos, [n.replace(" je Fahrt, 14 Tage", " (gewählt)").replace(" (HF auf VO2)", "*") for n in names], color=INK); axs[0].invert_yaxis()
    fig.supxlabel("mittlerer Fehler gegen Garmin bei gleichen Eingaben, ml/kg/min", fontsize=10, color=MUTED)
    return fig


def fig_block(E, res):
    fig, ax = plt.subplots(figsize=(10, 3.9))
    z = E[E.date >= pd.Timestamp(res["stichtag_block"])]
    ax.plot(z.date, z.g, "o", ms=5, mfc=ORANGE, mec="white", mew=.6, label="Garmin")
    q = broken(z, "schaetzung")
    ax.plot(q.index, q.values, color=BLUE, lw=2, label="Verfahren mit Garmins HFmax und Gewicht")
    ax.set_ylabel("ml/kg/min"); ax.legend(loc="upper left", ncols=2, borderaxespad=0, bbox_to_anchor=(0, 1.13)); comma(ax); months(ax, 1)
    return fig


def fig_five(res):
    fig, ax = plt.subplots(figsize=(8.2, 4.2))
    z = pd.DataFrame(res["probe_5min"]); x, d, top = 100 * z.hf_anteil, z.app - z.sitko, z.hf_anteil >= FULL_EFFORT
    ax.axhline(0, color=GRAY, lw=1); ax.axvline(100 * FULL_EFFORT, color=GRAY, lw=1, ls=(0, (4, 3)))
    ax.plot(x[~top], d[~top], "o", ms=6.5, mfc=GRAY, mec="white", mew=.6, label="noch Reserve"); ax.plot(x[top], d[top], "o", ms=6.5, mfc=BLUE, mec="white", mew=.6, label="nahezu maximal")
    ax.set(xlabel="Puls am Ende der besten 5 Minuten, % der HFmax", ylabel="App minus Leistungsformel"); comma(ax, x=True); ax.legend(loc="lower left", ncols=2, borderaxespad=0, bbox_to_anchor=(0, 1.01))
    return fig


def fig_change(V, res):
    fig, ax = plt.subplots(figsize=(5.6, 5.2))
    m = float(max(V.garmin.abs().max(), V.app.abs().max())) + .4
    ax.axhline(0, color=GRAY, lw=.8); ax.axvline(0, color=GRAY, lw=.8); ax.plot([-m, m], [-m, m], color=GRAY, lw=1, ls=(0, (4, 3)))
    ax.plot(V.garmin, V.app, "o", ms=4.5, mfc=BLUE, mec="white", mew=.4, alpha=.55)
    ax.set(xlim=(-m, m), ylim=(-m, m), aspect="equal", xlabel="Änderung bei Garmin in 4 Wochen", ylabel="Änderung der Schätzung in 4 Wochen"); comma(ax, x=True)
    ax.text(m * .97, m * .86, "gleich", ha="right", va="bottom", rotation=45, rotation_mode="anchor", color=MUTED, fontsize=9)
    return fig


def fig_outdoor(O, res):
    fig, ax = plt.subplots(figsize=(8.2, 4.4))
    change = pd.Timestamp(res["geraetewechsel"]); z = O[O.temp.notna()]
    ax.axhline(0, color=GRAY, lw=1); ax.axvline(25, color=GRAY, lw=1, ls=(0, (4, 3)))
    for part, color, name in ((z[z.date < change], GRAY, "frühere Geräte"), (z[z.date >= change], BLUE, "heutige Geräte")):
        ax.plot(part.temp, part["diff"], "o", ms=5.5, mfc=color, mec="white", mew=.5, label=name)
    ax.text(25.3, ax.get_ylim()[1], "darüber nicht gewertet", va="top", color=MUTED, fontsize=9.5)
    ax.set(xlabel="mittlere Temperatur der Fahrt, °C", ylabel="draußen minus drinnen (Rohwert)"); comma(ax, x=True); ax.legend(loc="lower left", ncols=2, borderaxespad=0, bbox_to_anchor=(0, 1.01))
    return fig


def fig_hfmax(H, B, limit, day):
    fig, (ax, b) = plt.subplots(1, 2, figsize=(10.4, 4.3), width_ratios=(1.45, 1))
    low, g = limit - HF_BELOW, B[B.gut]
    z = H[(H.sensor != "Handgelenk") & (H.s10 >= low)]
    view = (low - .5, max(limit, z.s10.max(), g.puls.max()) + 1.5)
    for name, color, size, label in (("nicht gemeldet", GRAY, 4.5, "Halle, Sensor nicht gemeldet"), ("Garmin-Gurt", ORANGE, 5.5, "Garmin-Gurt"), ("Polar-Gurt", BLUE, 5.5, "Polar-Gurt")):
        q = z[z.sensor == name]
        ax.plot(q.datum, q.s10, "o", ms=size, mfc=color, mec="white", mew=.6, label=label)
    ax.axhline(limit, color=INK, lw=1, zorder=1); ax.text(z.datum.min(), limit + .3, f"hinterlegt: {limit:g}", va="bottom", fontsize=9.5, color=INK)
    new = z[z.datum >= z.datum.max() - pd.Timedelta(days=365)].sort_values("s10").iloc[-1]      # höchster Wert der letzten zwölf Monate
    ax.annotate(f"{new.datum:%d.%m.%Y}", (new.datum, new.s10), xytext=(0, 7), textcoords="offset points", ha="center", fontsize=9.5, color=INK)
    ax.set(ylabel="höchster Puls der Fahrt, 10-s-Mittel", ylim=view); months(ax, 6); ax.legend(loc="lower left", ncols=3, borderaxespad=0, bbox_to_anchor=(0, 1.01), columnspacing=1.2, handletextpad=.2)
    b.axhline(limit, color=INK, lw=1); b.plot(g.s, g.puls, "o", ms=3.2, mfc=BLUE, mec="none", alpha=.8)
    b.set(xlabel="Sekunden", ylim=view, xlim=(g.s[g.puls > view[0]].min() - 5, g.s[g.puls > view[0]].max() + 5)); b.tick_params(labelleft=False)
    b.set_title(f"Polar-Gurt am {day:%d.%m.%Y}, jeder Punkt ein Herzschlag", loc="left", fontsize=11, color=INK)
    for q in (ax, b): q.yaxis.set_major_locator(matplotlib.ticker.MultipleLocator(5))
    fig.tight_layout(w_pad=2)
    return fig


def table(head, rows):
    cell = lambda c, tag: f"<{tag}{'' if i == 0 else ' class=n'}>{html.escape(str(c))}</{tag}>"
    out = "<table><tr>"
    for i, c in enumerate(head): out += cell(c, "th")
    for r in rows:
        out += "</tr><tr>"
        for i, c in enumerate(r): out += cell(c, "td")
    return out + "</tr></table>"


def main(folder):
    out = Path(folder)
    res = json.loads((out / "ergebnis.json").read_text(encoding="utf-8"))
    R, G, O, E = (pd.read_csv(out / f"{n}.csv", parse_dates=["date"]) for n in ("reihe", "garmin_referenz", "draussen", "gleiche_eingaben"))
    figs = {"bild_1_verlauf": fig_course(R, G, res), "bild_2_fehler": fig_errors(res), "bild_3_pruefblock": fig_block(E, res),
            "bild_4_vier_wochen": fig_change(pd.read_csv(out / "vier_wochen.csv"), res), "bild_5_draussen": fig_outdoor(O, res)}
    if res["probe_5min"]:
        figs["bild_6_fuenf_minuten"] = fig_five(res)
    hf = json.loads((out / "hfmax.json").read_text(encoding="utf-8")) if (out / "hfmax.json").exists() else None
    if hf:
        figs["bild_7_hfmax"] = fig_hfmax(pd.read_csv(out / "hfmax.csv", parse_dates=["datum"]), pd.read_csv(out / "hfmax_schlaege.csv"), R.athlete_max_hr.iloc[-1], pd.Timestamp(hf["schlaege"]["datum"]))
    img = {}
    for n, f in figs.items():
        f.savefig(out / f"{n}.png", bbox_inches="tight", facecolor="white"); plt.close(f)
        img[n] = "data:image/png;base64," + base64.b64encode((out / f"{n}.png").read_bytes()).decode()
    pic = lambda n, alt, cap, w=100: f'<figure><img src="{img[n]}" alt="{html.escape(alt)}" style="width:{w}%"><figcaption>{cap}</figcaption></figure>'

    ch = next(v for v in res["vergleich"] if v["verfahren"] == CHOSEN and v["kalibrierung"] == "Gerade")
    ho, vw, k, d, lev, use, hh = (res[x] for x in ("zurueckgehalten", "vier_wochen", "kalibrierung", "draussen", "hebel", "auswertbar", "hoehe"))
    line = lambda name, f: [name + (" (gewählt)" if name == CHOSEN else "")] + [de(f(m), 2) for m in MONTHS] + [de(ho[name]["mae"], 2)]
    notes = (out / "befunde.html").read_text(encoding="utf-8") if (out / "befunde.html").exists() else ""
    five, same = pd.DataFrame(res["probe_5min"]), hh["gleiche_hfmax"]
    probe = ""
    if len(five):
        full = five[five.hf_anteil >= FULL_EFFORT]; gap = full.app - full.sitko
        probe = f"""<p>Zweite Probe, unabhängig von Garmin: Aus der besten 5-Minuten-Leistung folgt nach Sitko u. a. (2022) VO2max = 16,6 + 8,87 · W/kg, geeicht an Labormessungen.
Das gilt nur für Maximalversuche. Von {len(five)} Fahrten mit gleichmäßigen fünf Minuten und hohem Puls waren {len(full)} nahezu maximal; dort weicht die App im Mittel um {de(gap.mean(), 1, True)} ab (von {de(gap.min(), 1, True)} bis {de(gap.max(), 1, True)}).
Die Formel selbst streut zwischen Personen um rund 5. Die Probe stützt die Höhe also, beweist sie aber nicht.</p>
{pic("bild_6_fuenf_minuten", "Abstand der App zur Leistungsformel über dem Puls am Ende der fünf Minuten", "Wer noch Reserve hat, wird von der Formel unterschätzt. Links liegt die App deshalb darüber, nahe am Maximalpuls verschwindet der Abstand.", 85)}"""
    maxhr = ""
    if hf:
        own = (out / "befunde_hfmax.html").read_text(encoding="utf-8") if (out / "befunde_hfmax.html").exists() else ""
        maxhr = f"""<h2>Ist die HFmax belegt?</h2>
{own}
{pic("bild_7_hfmax", "Höchster Puls je Fahrt nach Sensor und eine Spitze Schlag für Schlag", f"Links jede Radfahrt mit einem 10-s-Mittel ab {R.athlete_max_hr.iloc[-1] - HF_BELOW:g}, ohne Handgelenkmessungen. Rechts die höchste Spitze, zu der die Abstände der einzelnen Schläge vorliegen: Im besten Abschnitt von 15 Sekunden liegen alle {hf['schlaege']['n']} auswertbaren Schläge bei {hf['schlaege']['kuerzester']:.0f} bis {hf['schlaege']['laengster']:.0f} ms, das sind {60000 / hf['schlaege']['laengster']:.0f} bis {60000 / hf['schlaege']['kuerzester']:.0f} Schläge pro Minute.")}
<p>Der Puls aus den einzelnen Schlägen und die Anzeige des Gurts stimmen über {hf['rr']['fahrten']} Fahrten überein: Unterschied im Median {de(hf['rr']['median'], 2, True)}, bei 90 % zwischen {de(hf['rr']['q05'], 1, True)} und {de(hf['rr']['q95'], 1, True)}.
Intervals kappt den Puls an der hinterlegten HFmax, in {hf['gekappt']['genau_an_der_grenze']} von {hf['gekappt']['fahrten']} betroffenen Fahrten auf die Sekunde genau.</p>"""
    body = f"""
<h1>Rad-VO2max: Auswertung gegen die Garmin-Werte</h1>
<p class=m>{len(G)} Garmin-Werte, {use['fahrten']} Radfahrten mit Leistung und Puls, davon {use['mit_schaetzung']} mit verwertbaren Abschnitten. Verfahren Version {res['verfahren_version']}. Alle Fehler in ml/kg/min.</p>
<h2>Ergebnis</h2>
{table(["Mittlerer Fehler gegen Garmin", *MONTHS.values(), "Prüfblock"], [line(CHOSEN, lambda m: ch[f"mae{m}"])] + [line(t, lambda m, t=t: res["trivial"][t][m]) for t in TRIVIAL])}
<p>Verglichen wird bei gleichen Eingaben: mit der HFmax und dem Gewicht, die Garmin zum Zeitpunkt der Fahrt hinterlegt hatte ({res['gemeinsame_werte']} der {len(G)} Werte). So zählt nur das Rechenverfahren und kein Fehler im Garmin-Profil.
Die ersten drei Spalten zeigen den Einsatzfall: Geeicht wird nur mit Garmin-Werten vor einem Stichtag, geprüft 3, 6 und 12 Monate später ({ch['stichtage3']}, {ch['stichtage6']} und {ch['stichtage12']} monatliche Stichtage). Im Prüfblock ab {pd.Timestamp(res['stichtag_block']):%d.%m.%Y} liegen {ho[CHOSEN]['n']} Werte.</p>
{pic("bild_2_fehler", "Mittlerer Fehler je Verfahren", "Alle geprüften Verfahren. Blau: gewählt. Hellgrau: triviale Schätzer, die nichts aus den Fahrten lernen. * Regression der Herzfrequenz auf die Sauerstoffaufnahme.")}
<h2>Was die App zeigt und was Garmin gezeigt hat</h2>
<p>Die App rechnet mit HFmax und Gewicht aus Intervals. Sie liegt damit im Mittel {de(abs(hh['alle']['bias']), 1)} {'unter' if hh['alle']['bias'] < 0 else 'über'} der damaligen Anzeige bei Garmin.</p>
{pic("bild_1_verlauf", "Zeitverlauf der Garmin-Werte und der App-Werte, darunter die hinterlegte HFmax", "Oben die Werte, unten die HFmax, mit der jeweils gerechnet wurde. Lücken: mehr als 45 Tage ohne verwertbare Fahrt.")}
{f"<p>Erste Probe: Vom {pd.Timestamp(same['von']):%d.%m.} bis {pd.Timestamp(same['bis']):%d.%m.%Y} hatte Garmin dieselbe HFmax wie Intervals ({same['n']} Werte). Dort liegt die App im Mittel {de(abs(same['bias']), 1)} {'unter' if same['bias'] < 0 else 'über'} Garmin. Das Mittel solcher Abschnitte schwankt ohnehin mit einer Standardabweichung von {de(hh['streuung_abschnitte'], 1)}, auch wenn beide Seiten mit denselben Angaben rechnen. Wegen des kurzen Zeitraums ist das nur eine schwache Probe.</p>" if same else ""}
{probe}
{maxhr}
{notes}
<h2>Der zurückgehaltene Block im Einzelnen</h2>
{pic("bild_3_pruefblock", "Garmin-Werte und Schätzung im Prüfblock", "Beide Reihen mit Garmins HFmax und Gewicht, geeicht nur mit Werten vor dem Block.")}
{table(["Verfahren", "Fehler", "Versatz", "Streuung", "Werte"], [[n, de(v["mae"], 2), de(v["bias"], 2, True), de(v["sd"], 2), v["n"]] for n, v in ho.items()])}
<h2>Veränderungen über 4 Wochen</h2>
{pic("bild_4_vier_wochen", "Vier-Wochen-Änderung bei Garmin gegen Änderung der Schätzung", f"Je Punkt ein Tag mit Garmin-Wert, nur Paare mit unveränderter HFmax. Zusammenhang r = {de(vw['r'], 2)}; bei Garmin-Änderungen ab 1,5 stimmt die Richtung in {100 * vw['richtung']:.0f} % der Fälle (n = {vw['n_gross']}). Mittlerer Fehler der Änderung {de(vw['mae'], 2)}, bei der Annahme „keine Änderung“ {de(vw['mae_ohne_aenderung'], 2)}.", 62)}
<h2>Draußen gegen drinnen</h2>
{pic("bild_5_draussen", "Abweichung der Außenfahrten von den Innenfahrten über der Temperatur", "Rohwert jeder Außenfahrt minus Median der Innenfahrten im Umkreis von 28 Tagen.", 85)}
{table(["Gruppe", "Mittel", "Standardfehler", "Fahrten"], [[n, de(v["mittel"], 2, True), de(v["se"], 2), v["n"]] for n, v in d.items()])}
<h2>Eichung und Hebel</h2>
<p>Anzeige = {de(k['app_offset'], 1)} + {de(k['app_anstieg'], 2)} · Rohstand (ungerundet {de(k['offset'], 2)} und {de(k['anstieg'], 3)}; Anstieg mit 95 % Wahrscheinlichkeit zwischen {de(k['anstieg_95'][0], 2)} und {de(k['anstieg_95'][1], 2)}, nur aus Zeiten gleicher HFmax {de(k['anstieg_gleiche_hfmax'], 2)}).
Bei gleichen Eingaben trifft die App die {k['gleiche_eingaben']['n']} Garmin-Werte damit im Mittel auf {de(k['gleiche_eingaben']['mae'], 2)} genau.</p>
{table(["Fehler in den Profilwerten", "Wirkung auf die Anzeige"], [[n.replace("-", "−"), de(v, 2, True)] for n, v in lev.items()])}
<h2>Alle Verfahren mit beiden Arten der Eichung</h2>
{table(["Verfahren", "Eichung", "r", *MONTHS.values()], [[v["verfahren"], v["kalibrierung"], de(v["r"], 2)] + [de(v[f"mae{m}"], 2) for m in MONTHS] for v in res["vergleich"]])}
"""
    css = "body{font:16px/1.55 'Segoe UI',system-ui,sans-serif;color:#191919;background:#fff;max-width:920px;margin:32px auto;padding:0 20px}h1{font-size:26px;margin:0 0 4px}h2{font-size:19px;margin:34px 0 8px}" \
          "table{border-collapse:collapse;margin:12px 0;font-size:14.5px}th,td{text-align:left;padding:5px 14px 5px 0;border-bottom:1px solid #e7e7e7;vertical-align:top}th{color:#666;font-weight:600}.n{text-align:right;font-variant-numeric:tabular-nums}" \
          "figure{margin:18px 0}figcaption{color:#666;font-size:14px;margin-top:4px}.m{color:#666}li{margin:4px 0}td.t{text-align:left}"
    (out / "Auswertung.html").write_text(f"<!doctype html><html lang=de><meta charset=utf-8><meta name=viewport content='width=device-width'><title>Rad-VO2max: Auswertung</title><style>{css}</style><body>{body}</body></html>", encoding="utf-8")
    print("geschrieben:", ", ".join([*img, "Auswertung.html"]))


if __name__ == "__main__":
    main(sys.argv[1])