# Rad-VO2max: Verfahren, Herkunft der Parameter, Neukalibrierung

Die App schätzt aus Leistung, Herzfrequenz und Gewicht eine Rad-VO2max und zeigt ihren Verlauf, auch für
Fahrten, die nicht bei Garmin landen. Geeicht ist sie am Rechenverfahren von Garmin/Firstbeat, gerechnet wird
mit HFmax und Gewicht aus intervals.icu. Der Wert steht neben dem Zustandsscore und geht nicht in ihn ein.

Der Rechenkern liegt zweimal vor: in Kotlin für die App (`domain/CyclingVo2max.kt`) und in Python als
Referenz für die Kalibrierung (`tools/vo2max/method.py`). Beide rechnen dasselbe; `Vo2maxParityTest`
prüft das an echten Fahrten.

## Verfahren (Version 1)

**1. Je Fahrt.** Leistung und Herzfrequenz kommen auf ein Sekundenraster. Darüber läuft ein 3-Minuten-Fenster
in Schritten von 15 s. Ein Fenster zählt, wenn

- es keine Lücke enthält (Pause, Sensorausfall),
- die Leistung gleichmäßig ist: Streuung der 30-s-Mittel und Unterschied der beiden Fensterhälften
  höchstens 10 % des Mittels,
- die Herzfrequenz (Mittel der letzten 60 s) bei 70 bis 100 % der HFmax liegt,
- es nach der dritten Fahrtminute beginnt.

Aus der mittleren Leistung folgt die Sauerstoffaufnahme:

    VO2 [ml/kg/min] = (12,35 · Leistung [W] + 300) / Gewicht [kg]

Durch die Punkte (Herzfrequenz | VO2) und den Ruhepunkt (45/min | 3,5 ml/kg/min) läuft eine Gerade nach
kleinsten Quadraten. Ihr Wert bei der HFmax ist der **Rohwert** der Fahrt:

    Rohwert = 3,5 + Σ(x·y) / Σ(x²) · (HFmax − 45)      mit x = HF − 45, y = VO2 − 3,5

**2. Über Fahrten.** Eine einzelne Fahrt streut stark (Tagesform, Hitze, Koffein). Der **Stand** ist deshalb
ein Mittel, in dem jede Fahrt mit `exp(−Alter in Tagen / 14)` abklingt. Fahrten mit wenig nutzbarer Zeit
zählen weniger: volles Gewicht ab 20 Fenstern, das sind knapp 8 Minuten.

**3. Anzeige.** Der Stand wird geeicht:

    Anzeige = 11,8 + 0,83 · Stand

Beide Zahlen stammen aus dem Vergleich mit Garmin **bei gleichen Eingaben**: Verfahren und Garmin rechnen dort mit
derselben HFmax und demselben Gewicht, nämlich den damals im Garmin-Profil hinterlegten. So gleicht die Eichung nur
den Unterschied der Rechenwege aus. Die App nimmt danach die Angaben aus intervals.icu. War die HFmax bei Garmin zu
hoch, zeigt die App deshalb weniger als Garmin damals. Das ist Absicht: Fehler im Garmin-Profil sollen nicht in die
Anzeige gelangen.

**Eine HFmax für den ganzen Verlauf.** Jede Fahrt wird mit der HFmax ausgewertet, die zu ihrem Datum in
intervals.icu steht. Gezeigt wird der Verlauf aber einheitlich auf der heute geltenden (Rad-Sporteinstellung,
ersatzweise die Angabe der jüngsten Fahrt):

    Rohwert neu = 3,5 + (Rohwert − 3,5) · (HFmax neu − 45) / (HFmax alt − 45)

Körperlich ändert sich die HFmax in zwölf Monaten kaum, im Alter um etwa 0,7 Schläge im Jahr [4]. Eine neue Angabe
ist deshalb eine bessere Messung und keine Trainingswirkung. Ohne die Umrechnung stünde am Tag der Änderung ein
Sprung im Verlauf. Gegen eine echte Neuauswertung weicht die Umrechnung bei zwei Schlägen Änderung im Mittel um
0,15 je Fahrt ab, bei fünf um 0,3 bis 0,4, weil sich die 70-%-Grenze mit verschiebt.

**Prüfung der HFmax.** intervals.icu kappt den Puls an der hinterlegten HFmax; dort lässt sich nie ablesen, dass sie
zu niedrig ist. Stößt eine Fahrt bis auf einen Schlag an die HFmax, holt die App deshalb zusätzlich die ungekappte
Reihe (`raw_heartrate`) und bestimmt den höchsten belastbaren Puls: das größte 10-s-Mittel ohne Lücke und ohne Sprung
über 5 Schläge je Sekunde in der Minute davor. Bei allen anderen Fahrten genügt der Höchstwert aus der Fahrtenliste.
Verglichen wird der höchste Wert der letzten zwölf Monate:

| höchster Puls gegen HFmax | Anzeige |
|---|---|
| mindestens 2 Schläge darüber | „HFmax prüfen“ auf Kachel und Detailansicht |
| von 1 darunter bis 1 darüber | „HFmax passt“ oder „HFmax passt auf 1 Schlag“ mit Wert und Datum |
| darunter | „HFmax nicht erreicht“ mit Wert und Datum |

Nur ein Brustgurt kann eine HFmax belegen [5, 6], und die API nennt den Pulssensor nicht. Deshalb zählen nur Fahrten
mit Leistungsdaten: Sie kommen fast immer von Radcomputer oder Trainingssoftware mit Brustgurt, Fahrten ohne Leistung
dagegen oft von der Uhr am Handgelenk. Aus demselben Grund übernimmt die App einen höheren Wert nie von selbst,
sondern bittet um Prüfung. Ein nicht erreichter Wert ist kein Fehler, solange keine Ausbelastung dabei war.

**Güte.** Maßgeblich ist die Summe der abgeklungenen Gewichte am heutigen Tag: ab 4 „gut“, ab 2 „mittel“,
darunter „gering“. Ein neuer Stand wird erst ab 2 gezeigt; bis dahin bleibt der letzte mit seinem Alter
stehen. Ohne neue Fahrten sinkt die Güte von selbst.

**Nicht gewertet** werden Fahrten ohne Leistung, Herzfrequenz, Gewicht oder HFmax, Außenfahrten über 25 °C
und über Strava importierte Fahrten, deren Werte die API nicht herausgibt. E-Bike-Fahrten und andere
Sportarten bleiben ganz außen vor. Die Detailansicht nennt zu jeder Fahrt den Grund.

## Herkunft der Parameter

„Aus Daten“ heißt: an mehreren Hundert Radfahrten eines Athleten mit bekanntem Garmin-Wert bestimmt.

| Parameter | Wert | Herkunft |
|---|---|---|
| VO2 aus Leistung | 12,35 und 300 | belegt: Firstbeat-Patent [1]. Woher die Zahlen dort stammen, nennt es nicht |
| Fahrtbeginn auslassen | 180 s | belegt: Patent [1], „erste 3 Minuten“ |
| VO2 in Ruhe | 3,5 ml/kg/min | belegt: übliche Definition von 1 MET |
| Fensterlänge | 180 s | aus Daten; 120 bis 240 s sind gleichwertig |
| Gleichmäßigkeit | 10 % auf 30-s-Mitteln | aus Daten; 5 bis 15 % sind wenig schlechter |
| untere HF-Grenze | 70 % HFmax | aus Daten; 65 und 75 % waren schlechter |
| Ruhepuls der Geraden | 45/min | aus Daten; 45 bis 55 sind gleichwertig. Fester Teil des Verfahrens, nicht der gemessene Ruhepuls |
| Zeitkonstante | 14 Tage | aus Daten: 14 bis 28 Tage treffen die Höhe ähnlich gut. 14 Tage zeigen Änderungen über vier Wochen deutlicher (Richtung in 85 statt 78 % richtig) |
| Hitzegrenze draußen | 25 °C | aus Daten: darüber fällt der Rohwert um rund 3 zu niedrig aus. Der Abstand zu Garmin wird durch den Ausschluss nicht kleiner |
| Eichung | 11,8 und 0,83 | aus Daten: Ausgleichsgerade gegen die Garmin-Werte bei gleicher HFmax und gleichem Gewicht. Aus Zeiten unveränderter HFmax allein ergibt sich derselbe Anstieg (0,84) |
| Schritt, HF-Ende, Haltezeit | 15 s, 60 s, 5 s | angenommen |
| Mindestleistung | 60 W | angenommen, schließt Rollen aus |
| volles Gewicht | 20 Fenster | angenommen, Wirkung gering |
| Güte „mittel“ und „gut“ | 2 und 4 | angenommen |
| höchster Puls | 10-s-Mittel | aus Daten: auf mehr als hundert Gurtfahrten weicht es im Median um 0,1 von der Rechnung aus den Einzelschlägen ab, bei 90 % um höchstens 0,5 |
| Sprunggrenze beim höchsten Puls | 5 je Sekunde, 60 s zurück | aus Daten: Keine der höchsten Gurtspitzen ändert sich, vier von fünf Fehlspitzen vom Handgelenk fallen weg |
| Fahrten für die Prüfung der HFmax | nur mit Leistungsdaten | aus Daten: Mit Leistung kam eine unter mehreren Hundert Fahrten vom Handgelenk, ohne Leistung mehr als jede zweite |
| Hinweis „HFmax prüfen“ | ab 2 Schlägen | angenommen: Zwei Schläge ändern die Anzeige um bis zu 0,8 und erreichen damit die Größenordnung eines Trends |
| Pfeil beim Trend | ab ±1,0 in 28 Tagen | angenommen, liegt über dem üblichen Rauschen |
| Plausibilitätsgrenzen | Leistung 0–2000 W, Puls 30–240/min, Gewicht 30–250 kg, HFmax 100–230/min | angenommen |

## Abweichungen von der Ausgangsanalyse

Die Entwicklung begann mit einer KI-Recherche zum Firstbeat-Verfahren. Sie wurde an den Primärquellen und an
Daten geprüft. Was anders umgesetzt ist:

| Vorschlag der Analyse | Umgesetzt | Grund |
|---|---|---|
| Rohe Leistung höchstens ±5 % um den Median | Streuung von 30-s-Mitteln höchstens 10 % | Draußen erfüllte keine einzige Fahrt die ±5 %. Sie waren aus „±1 m/s“ abgeleitet; im Beispielcode des Patents gilt diese Toleranz aber dem VO2 in ml/kg/min, und gerechnet wird dort mit 10-s-Werten |
| Zeilen mit Pause oder 0 W löschen, dann Fenster bilden | Fenster nur auf lückenloser Zeitachse | Sonst laufen Fenster über Pausen hinweg, und Erholung zählt als Belastung |
| Freie Regression je Fahrt ab drei HF-Stufen, sonst Swain-Formel | immer Gerade durch den Ruhepunkt | Gleichmäßige Fahrten haben zu wenige HF-Stufen. Die freie Regression war je Fahrt und über mehrere Fahrten ungenauer, die Swain-Formel ebenso |
| Untergrenze aus der besten 3-min-Leistung | keine | In den Garmin-Werten ist sie nicht erkennbar; nach harten Intervallen läge sie zu hoch |
| 4-min-Fenster | 3 min | Gleich genau, aber mehr Fahrten sind verwertbar |
| Median über 28 Tage oder Kalman-Filter | abklingendes Mittel, 14 Tage | Der Median war ungenauer. Ein Kalman-Filter war auf den Entwicklungsdaten etwas genauer, im zurückgehaltenen Block und über alle Werte praktisch gleich. Das Mittel ist einfacher |
| Nur die ersten 60 bis 90 Minuten werten | ganze Fahrt | Der Drift ist messbar, eine Begrenzung auf 90 Minuten verbesserte den Fehler aber nicht |
| Innenfahrten ab 22 °C ausschließen | nur draußen, ab 25 °C | Für Innenfahrten liegen kaum Temperaturen vor |
| Untergrenze aus der besten 5-min-Leistung (Sitko [3]) | nur als Probe der Höhe | Die Formel gilt für Maximalversuche. Bei Fahrten mit Reserve lag sie 1 bis 6 zu tief |
| Nur 80 bis 100 U/min, Fenster mit HF-Anstieg verwerfen | nicht umgesetzt | Nicht eigens geprüft |
| Abnahme bei mittlerem Fehler ≤ 1,5 | Vergleich mit trivialen Schätzern | Ein konstanter Wert schafft das auch, wenn die Garmin-Werte wenig streuen |

## Genauigkeit und Grenzen

- **Rechenweg.** Bei gleichen Eingaben lag der mittlere Fehler gegen Garmin drei, sechs und zwölf Monate nach der
  letzten Eichung bei 0,9, 1,0 und 1,3 ml/kg/min, in einem zurückgehaltenen Block bei 1,1. Der eingefrorene letzte
  Garmin-Wert (2,8 bis 6,7) und der Mittelwert aller Garmin-Werte (5,1 bis 8,8) waren überall deutlich schlechter,
  das Mittel der letzten zwölf Monate ebenso (4,2 bis 8,3; im zurückgehaltenen Block 2,1).
- **Höhe.** Einen Laborwert zum Vergleich gibt es nicht. Für die Rad-VO2max nennt der Hersteller selbst nur eigene
  Zahlen (29 Personen) [2]. Zwei Proben stützen die Höhe, beweisen sie aber nicht: In drei Wochen, in denen Garmin
  dieselbe HFmax hatte wie intervals.icu, lag die App erst deutlich unter Garmin und am Ende gleichauf, im Mittel
  1,2 darunter. Bei sechs nahezu maximalen 5-Minuten-Leistungen wich sie im Mittel um 0,1 von der an Labormessungen
  geeichten Formel von Sitko u. a. [3] ab, höchstens um 1,1. Diese Formel streut zwischen Personen um rund 5.
- **Ein Athlet.** Eichung und Parameter stammen von einer Person. Für andere stimmt der Verlauf eher als die Höhe.
- **Kurze Zeiträume.** Eine Einzelfahrt streut um rund ±3. Änderungen über vier Wochen zeigt die App gedämpft, mit
  etwa 70 % der Ausschläge von Garmin. Bei Garmin-Änderungen ab 1,5 stimmte die Richtung in 85 % der Fälle.
- **HFmax.** Der größte Fehlerhebel: 5 Schläge verschieben die Anzeige um 1 bis 2 ml/kg/min, umso mehr, je höher die
  VO2max und je niedriger die HFmax ist. Ein Kilogramm Gewicht macht 0,4 bis 0,7 aus. Ein im Training gemessener
  Höchstwert ist immer eine Untergrenze; Wettkampf und harte Intervalle ergaben bei Läufern sogar höhere Werte als der
  Labortest [7]. Die Prüfung in der App erkennt eine zu niedrige HFmax, eine zu hohe nur dann, wenn der Nutzer sich
  ausbelastet hat.
- **Draußen und drinnen.** Bis 25 °C ist kein Unterschied belegt, deshalb gibt es keine Korrektur. Neue Geräte
  können trotzdem einen Versatz mitbringen; das zeigt erst eine Neukalibrierung.
- **Nachträgliche Änderungen.** Jede Fahrt wird genau einmal ausgewertet. Eine neue HFmax in der Rad-Sporteinstellung
  gilt sofort für den ganzen Verlauf. Wer dagegen das Gewicht einer schon gewerteten Fahrt ändert, sieht das nicht in
  der App. Fehlten Gewicht oder HFmax ganz, sieht die App bei der nächsten neuen Fahrt noch einmal nach.
- **Kein Medizinprodukt.**

## In der App

| Baustein | Aufgabe |
|---|---|
| `domain/CyclingVo2max.kt` | Rechenkern ohne Android: Fahrt, Verlauf, Güte, Trend |
| `repo/Vo2maxRepository.kt` | neue Fahrten finden, je Fahrt einmal auswerten, Netzfehler, Drosselung |
| `data/Vo2maxStore.kt` | `vo2max.json`: Ergebnis je Fahrt mit Verfahrensstand, Gewicht und HFmax |
| `data/SnapshotMapper.vo2max` | Texte für Kachel und Detailansicht |
| `ui/Vo2maxUi.kt`, `Vo2maxChart` | Kachel, Detailansicht, Diagramm |

- Beim ersten Start holt die App die Radfahrten der letzten zwölf Monate, neueste zuerst: eine Anfrage für die
  Liste, danach eine je Fahrt. Später kostet jede neue Fahrt eine Listenanfrage und einen Stream, den sich
  Kraftdaten und VO2max teilen. Fahrten an der HFmax kosten eine weitere Anfrage für den ungekappten Puls. Ohne neue
  Fahrt gibt es keinen Abruf.
- Sind viele Fahrten auf einmal nachzuholen, vor allem bei einer Neuinstallation, werden die der letzten Wochen
  zweimal übertragen: Die Kraftdaten holen sie zuerst, und der gemeinsame Zwischenspeicher fasst nur vier Fahrten.
- Im Morgenlauf kommt die Auswertung zuletzt, nach Widget und Meldung, und höchstens drei Minuten lang.
- Liefert die API den ungekappten Puls nicht, wird die Fahrt trotzdem gewertet; nur die Prüfung der HFmax lässt sie aus.
- Gewicht und HFmax stehen an der Fahrt. Fehlt dort das Gewicht, gilt der letzte Wellness-Eintrag der 30 Tage davor,
  soweit der Wellness-Abruf der App reicht (gut neun Monate). Fehlt die HFmax, gilt die Rad-Sporteinstellung.
- Ohne Netz pausiert der Abruf eine Minute, bei Drosselung (429), abgelehntem Schlüssel (401) oder drei Serverfehlern
  in Folge 15 Minuten. Scheitert nur eine einzelne Fahrt, ruht sie sechs Stunden. Fertige Fahrten bleiben gespeichert.
- Ändert sich `CyclingVo2max.VERSION`, verwirft die App alle Auswertungen und rechnet die zwölf Monate neu.

## Neu kalibrieren

Sinnvoll bei neuen Garmin-Vergleichswerten, etwa nach Fahrten mit paralleler Aufzeichnung oder nach einem
Gerätewechsel. Alles läuft auf dem eigenen Rechner. Export, Zwischenstände und Ergebnisse enthalten
Gesundheitsdaten und gehören nicht ins Repository; `/Daten/` ist dafür in `.gitignore` eingetragen.

```powershell
# einmalig: python -m venv Daten\_arbeit\venv, darin: pip install numpy pandas pyarrow matplotlib requests garmin-fit-sdk
$py = "Daten\_arbeit\venv\Scripts\python.exe"; $w = "Daten\_arbeit"; $e = "Daten\_ergebnis"

& $py tools\vo2max\unpack_fit.py  <Garmin-Export> $w                       # FIT-Dateien ohne Mailadresse im Namen
& $py tools\vo2max\extract_fit.py $w\fit $w\activity_files.json $w\garmin   # Sekundenwerte, ohne Positionen
$env:ICU_KEY = "<API-Key>"                                                  # nur für diese Sitzung, danach löschen
& $py tools\vo2max\icu_fetch.py $w\icu lists 2023-01-01 2026-12-31
& $py tools\vo2max\icu_fetch.py $w\icu streams
& $py tools\vo2max\icu_fetch.py $w\icu rawhr                                # ungekappter Puls der Fahrten an der HFmax
Remove-Item Env:ICU_KEY
& $py tools\vo2max\reference.py <Garmin-Export> $w                          # Garmin-Wert, HFmax und Gewicht je Fahrt
& $py tools\vo2max\evaluate.py  $w $e <Beginn des Prüfblocks> [<Datum Gerätewechsel>]
& $py tools\vo2max\hfmax.py     $w $e                                       # höchster Puls je Fahrt und Sensor
& $py tools\vo2max\report.py    $e                                          # Diagramme und Auswertung.html
```

Verglichen wird nur mit Garmin-Werten, zu denen HFmax und Gewicht im Garmin-Profil bekannt sind.

Vorher die HFmax prüfen: `hfmax.py` zeigt den höchsten Puls je Halbjahr getrennt nach Sensor. Belegt ist sie erst durch
eine Ausbelastung am Brustgurt, nicht älter als ein bis zwei Jahre. Handgelenkwerte zählen nicht.

1. Den Prüfblock vor dem ersten Lauf festlegen und danach nicht mehr verschieben. Wer Parameter ändert, um ihn
   besser zu treffen, hat keinen Prüfblock mehr.
2. `evaluate.py` gibt unter „Kalibrierung“ Versatz und Anstieg aus allen Werten aus. Gerundet eintragen in
   `tools/vo2max/method.py` (`OFFSET`, `SLOPE`) **und** in `CyclingVo2max.kt`.
3. In beiden Dateien `VERSION` um 1 erhöhen. Die App verwirft dann die gespeicherten Auswertungen und rechnet die
   zwölf Monate neu.
4. `parity.py <arbeitsordner>` ausführen, dann `Vo2maxParityTest`: Kotlin und Python dürfen höchstens 0,1
   auseinanderliegen. Ohne Vergleichsdaten wird der Test übersprungen, etwa in der CI.

Mit wenigen neuen Vergleichswerten (unter etwa 30 Fahrten) nur `OFFSET` anpassen und `SLOPE` belassen.

## Quellen

1. Firstbeat Technologies: *Fitness Test*, US 2011/0040193 A1 (erteilt als US 9,237,868 B2).
   <https://patents.google.com/patent/US20110040193A1/en>
2. Firstbeat: *Automated Fitness Level (VO2max) Estimation with Heart Rate and Speed Data*, Whitepaper 2014/2017.
   <https://www.firstbeat.com/wp-content/uploads/2017/06/white_paper_VO2max_30.6.2017.pdf>
3. Sitko S, Cirer-Sastre R, Corbi F, López-Laval I: *Five-Minute Power-Based Test to Predict Maximal Oxygen Consumption
   in Road Cycling*, Int J Sports Physiol Perform 2022;17(1):9–15. VO2max = 16,6 + 8,87 · W/kg (46 Personen).
   <https://doi.org/10.1123/ijspp.2020-0923>
4. Gellish RL u. a.: *Longitudinal modeling of the relationship between age and maximal heart rate*, Med Sci Sports Exerc
   2007;39(5):822–829. <https://doi.org/10.1097/mss.0b013e31803349c6>. Ob Ausdauertraining die HFmax zusätzlich senkt
   (3 bis 7 % laut Zavorsky, Sports Med 2000;29(1):13–26, <https://doi.org/10.2165/00007256-200029010-00002>), ist umstritten.
5. Gilgen-Ammann R, Schweizer T, Wyss T: *RR interval signal quality of a heart rate monitor and an ECG Holter at rest and
   during exercise*, Eur J Appl Physiol 2019;119(7):1525–1532. Brustgurt bei hoher Belastung: 99,4 % richtig erkannte
   Schläge. <https://doi.org/10.1007/s00421-019-04142-5>
6. Gillinov S u. a.: *Variable Accuracy of Wearable Heart Rate Monitors during Aerobic Exercise*, Med Sci Sports Exerc
   2017;49(8):1697–1703. Übereinstimmung mit dem EKG: Brustgurt 0,996, Uhren am Handgelenk 0,67 bis 0,92.
   <https://doi.org/10.1249/MSS.0000000000001284>
7. Semin K u. a.: *Discrepancy between training, competition and laboratory measures of maximum heart rate in NCAA division 2
   distance runners*, J Sports Sci Med 2008;7(4):455–460. <https://pubmed.ncbi.nlm.nih.gov/24149950/>

Die Angaben zu 4 bis 7 stammen aus PubMed.
