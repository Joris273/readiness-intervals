# Readiness

**Trainingsbereitschaft und Formaufbau für Ausdauersportler, auf Basis von
[intervals.icu](https://intervals.icu).** Die Android-App liest jeden Morgen HRV, Ruhepuls, Schlaf,
dein Befinden und die Trainingslast und macht daraus einen Tageswert mit einer klaren Empfehlung:
Intensität, nur Grundlage oder Ruhetag. Die geplante Einheit aus dem intervals.icu-Kalender wird
gegen diese Lage geprüft. Dazu kommen eine kurze tägliche Befindensabfrage mit Verlauf und eine
Formaufbau-Karte. Sie zeigt, ob die Trainingslast auch zu messbar mehr Leistung führt.

<p>
  <img src="docs/screenshots/uebersicht.png" width="200" alt="Tageswert mit Empfehlung">
  <img src="docs/screenshots/plan.png" width="200" alt="Empfehlung und Hinweis zur geplanten Einheit">
  <img src="docs/screenshots/befinden.png" width="200" alt="Tägliche Befindensabfrage">
  <img src="docs/screenshots/befinden-verlauf.png" width="200" alt="Befinden der letzten 28 Tage">
</p>
<p>
  <img src="docs/screenshots/formaufbau.png" width="200" alt="Formaufbau im Detail">
  <img src="docs/screenshots/kacheln.png" width="200" alt="Kennwerte: Form, HRV, Ruhepuls, Schlaf, Befinden, Gewicht">
  <img src="docs/screenshots/verlauf.png" width="200" alt="Verlauf von Fitness, Ermüdung, Belastung und Gewicht">
  <img src="docs/screenshots/vo2max.png" width="200" alt="Rad-VO2max mit Verlauf über zwölf Monate">
</p>

<sub>Screenshots aus der Demo-Variante mit einem synthetischen Athleten, keine echten Messwerte.</sub>

> **English summary:** Readiness is an Android app for **daily training readiness and fitness
> progression**, built on the intervals.icu API. Each morning it combines HRV (7-day ln-rMSSD trend
> against a 60-day individual baseline), resting heart rate, sleep, subjective wellness and training
> load into a score. It then gives a traffic-light recommendation: intensity, easy only, or rest,
> and checks the workout planned in the intervals.icu calendar against it. A six-item daily
> wellbeing check-in (Hooper/Saw style) is written back to intervals.icu and tracked for patterns.
> A single low day caps the verdict at amber. Red needs a trend or a second, independent marker, with a few explicit exceptions.
> A progression card compares training dose (CTL) with response (eFTP, aerobic efficiency,
> decoupling, low-cadence strength), with a per-marker noise band. Thresholds are calibrated by
> Monte Carlo simulation. **The app UI is German only.** Download the APK from the
> [latest release](https://github.com/Joris273/readiness-intervals/releases/latest).
> Not a medical device. Not affiliated with intervals.icu.

---

## Funktionen

- **Tageswert und Ampel:** HRV, Ruhepuls, Schlaf, Befinden und Form ergeben einen Wert von 0–100.
  Die Zahl ist der Erholungswert aus den Messwerten; der Belastungsabzug (bis 20 Punkte) steht klein
  daneben und fließt nicht in die Ampel ein. Die Empfehlung lautet „Grünes Licht für Intensität“,
  „Nur Grundlage / Z2“ oder „Ruhetag empfohlen“, jeweils mit Begründung.
- **HRV wie in der Trainingssteuerung üblich:** Entschieden wird über das 7-Tage-Mittel der
  Ln-rMSSD gegen dein persönliches Normalband aus bis zu 60 Tagen (Plews, Vesterinen). Ein Tageswert
  von mindestens 2 SD unter der Basis deckelt die Ampel auf Gelb. Ab 2,75 SD wird daraus Rot nur, wenn
  ein zweiter Marker mitzieht. Die Referenz, das 7-Tage-Fenster und die Wochenmittel werden mit
  denselben Ausreißergrenzen bereinigt (Median ± 3 × IQR/1,349 der Referenz). Eine hohe HRV bei
  hoher Last oder unruhigen Tageswerten wird nicht als „topfit“ gewertet, denn sie kann auf
  funktionelle Überlastung hindeuten.
- **Alles gegen deine eigene Norm:** Ruhepuls, Garmin-Schlafscore und Befinden werden gegen deine
  übliche Schwankung bewertet, nicht gegen feste Grenzen. Der Schlafbedarf kommt aus der Schlafdauer
  (Nacht plus Powernap) der letzten 60 Tage, ab 10 Nächten. Der abgeleitete Bedarf wird auf
  mindestens 7 Stunden angehoben. Einen eigenen Bedarf kannst du zwischen 4 und 12 Stunden eintragen;
  er gilt dann ohne Anhebung. Die Schlafdauer wird am Defizit gegen den Bedarf gemessen: kein
  Defizit 100 Punkte, 1 Stunde 80, 2 Stunden 50, 3 Stunden 25, ab 4 Stunden 10 (dazwischen linear).
  Liegt zusätzlich ein Schlafscore vor, zählt die Dauer zu 70 %, der Score zu 30 %.
- **Kein Wegbügeln:** Ein kritischer Wert in einem Bereich wird nicht durch gute Werte woanders
  ausgeglichen. Ein Ruhetag (Rot) braucht in der Regel einen bestätigenden zweiten Marker. Ohne
  Bestätigung reicht Rot bei einem Basiswert unter 58, bei einem Schlaf-Wochenschnitt unter 5 Stunden
  und bei einer angegebenen Krankheit. Ein externer Störfaktor hebt Rot auf Gelb zurück, sofern kein
  Trainingsgrund vorliegt (erzwungene Ruhe, tiefe Ermüdung oder ein anderer roter Grenzfaktor).
- **Belastung mit Verstand:** Harte Einheiten werden am Anteil der Fahrzeit in hohen Zonen erkannt.
  Ein zweiter Qualitätstag ist erlaubt, wenn die Erholungswerte stimmen. Nach dem dritten in Folge
  ist Entlastung fällig. Die Form wird relativ zur Fitness bewertet (TSB in % der CTL). Eine tiefe
  Form (unter −35 %) wird nur dann Ruhetag, wenn ein Messwert die Ermüdung bestätigt; sonst bleibt
  es bei Gelb. Der ACWR (EWMA über 7 und 28 Tage, bis gestern) ist ab 1,5 nur ein Hinweis, kein Gate.
  Die Tageslast kommt wie bei intervals.icu aus der Wellness-Reihe (ctlLoad); nur wo sie fehlt, zählt
  die Summe der Einheiten des Tages.
- **Zwei Muster:** Ein Sättigungshinweis erscheint, wenn das 7-Tage-Mittel der HRV deutlich über der
  Basis liegt und zugleich Streuung, Last, Ruhepuls oder Befinden auffällig sind. Dann höchstens
  Gelb. Ein Infekthinweis erscheint, wenn HRV und Ruhepuls heute und gestern jeweils mindestens
  1,5 SD aus der Basis fallen; auch dann höchstens Gelb.
- **Formaufbau:** Dosis (CTL) gegen Antwort: eFTP, aerobe Effizienz (um Intensität,
  Rolle/Straße und – bei genügend Einheiten – die Trittfrequenz bereinigt), Entkopplung und Kraft
  bei niedriger Trittfrequenz, dazu der Puls bei gleicher Leistung aus gleichmäßigen Abschnitten.
  Jeder Marker hat sein eigenes Rauschband. Bestwerte zählen nur dann als Veränderung, wenn im
  Vergleichszeitraum wirklich ein Maximalversuch gefahren wurde; Einheiten nach Plan gelten nicht
  als Maximalversuch. Fehlen Versuche, schlägt die App einen kurzen Test vor.
- **Geplante Einheit:** Liegt im intervals.icu-Kalender für heute eine Einheit, ordnet die App sie
  ein (Intensität, Reizart, Trittfrequenz) und sagt, ob sie zur heutigen Lage passt oder besser
  locker gefahren wird. Entscheiden tust du; der Kalender wird nie verändert. Die Einheit von morgen
  steht als Vorschau darunter.
- **Befinden als Gewohnheit:** Einmal am Tag sechs Fragen (Müdigkeit, Muskelkater, Stress,
  Stimmung, Motivation, Beschwerden), Erinnerung zu einer frei wählbaren Uhrzeit (Vorgabe 09:30).
  Die Antworten werden in die Wellness-Felder von intervals.icu geschrieben, offline zwischengespeichert
  und später nachgereicht. Der 28-Tage-Verlauf weist auf Auffälligkeiten hin: anhaltend erhöhte
  Werte, Abweichung von deinem Üblichen, Müdigkeit ohne Trainingsanlass, Stress und Müdigkeit
  zugleich, gedrückte Stimmung und Motivation, andauernde Beschwerden. Ab deutlichen Beschwerden
  gibt es kein Grün.
- **Gewicht als Kontext:** Kommt das Körpergewicht über intervals.icu (etwa von einer Waage),
  zeigt die App W/kg, den Verlauf mit 7-Tage-Mittel und zwei Hinweise: ein deutlich niedrigeres
  Morgengewicht (meist Flüssigkeit und Glykogen) und einen schnellen Verlust über Wochen. In den
  Tageswert geht das Gewicht bewusst nicht ein. Gerechnet wird nur mit echten Wiegetagen.
- **Rad-VO2max (geschätzt):** Aus Leistung, Herzfrequenz und Gewicht deiner Radfahrten schätzt die App eine
  VO2max und zeigt Trend, Verlauf und Güte, auch für Fahrten, die nicht bei Garmin landen. Geeicht ist sie am
  Verfahren von Garmin/Firstbeat, gerechnet wird mit HFmax und Gewicht aus intervals.icu. War dein Puls höher
  als die hinterlegte HFmax, weist die App darauf hin. Beim ersten Start wertet sie die letzten zwölf Monate
  aus, danach jede neue Fahrt einmal. Der Wert steht für sich und geht nicht in den Tageswert ein. Verfahren,
  Genauigkeit und Grenzen: [docs/VO2MAX.md](docs/VO2MAX.md).
- **Tageseintrag:** Powernaps und Störfaktoren wie Alkohol, Reise, Krankheit oder Messartefakt. Sie
  werden aus der Baseline ausgeschlossen und ändern die Deutung, nicht den Messwert.
- **Homescreen-Widgets** und ein **Morgenlauf** um 06:30 mit Benachrichtigung, sparsam über WorkManager.

## Installation

Die neueste APK findest du unter
**[Releases](https://github.com/Joris273/readiness-intervals/releases/latest)**.

1. Auf dem Handy die APK herunterladen und öffnen. Android fragt einmalig, ob Installationen aus
   dieser Quelle erlaubt sind.
2. Oder per PC mit USB-Debugging: `adb install readiness-4.5.apk`.
3. In der App unter ⚙ den **intervals.icu-API-Key** eintragen (intervals.icu → Settings →
   Developer Settings). Optional kannst du den eigenen Schlafbedarf eintragen (4 bis 12 Stunden,
   leer = aus der Historie).
4. Für die Werte brauchst du HRV, Ruhepuls und Schlaf in intervals.icu, etwa über Garmin, Oura
   oder Apple Health. Das Befinden trägst du direkt in der App ein. Mit Leistungsmesser und Streams
   wird die Formaufbau-Karte vollständig; dazu mit HFmax und Gewicht die Rad-VO2max.

Der API-Key liegt verschlüsselt im Android Keystore des Geräts. Die App spricht ausschließlich mit
intervals.icu. Sie liest dort Wellness, Aktivitäten, Kalender und Sporteinstellungen und schreibt
nur die sechs Befindensfelder des jeweiligen Tages.

## Entwicklung

Bauen, Testen, Signieren, Demo-Variante und Aufbau des Codes: **[ENTWICKLUNG.md](ENTWICKLUNG.md)**.

- `app/`: Android-App (Kotlin, Jetpack Compose, Glance, WorkManager; Android 8 bis 17, Ziel-API 37), 332 Unit-Tests
- Die gesamte Auswertung (`domain/`) ist reines Kotlin ohne Android und ohne Emulator testbar.
  Die Schwellen und Gewichte der Regeln stehen an einer Stelle (`ScoringParams.kt`); die Ampelschwellen
  sind per Monte-Carlo-Simulation geprüft. Kurvenformen der Teilscores (`ScoreEngine`) und einzelne
  Fenster stehen als Literale im Code. An unauffälligen Tagen zeigt die App in rund 6 % der Fälle nicht GRÜN;
  eine echte HRV-Absenkung (−2 SD über fünf Tage) erkennt sie zu 88 %. Das gilt für voneinander unabhängige
  Tage; mit realistisch korrelierten HRV-Werten (ρ = 0,4) sind es rund 12 % und 86 %. Eine Absenkung um
  nur −1 SD über sieben Tage erkennt die Trendregel zu rund 59 % (Fehlalarm ohne Absenkung rund 2 %):
  die Trennschärfe ist dort begrenzt.

## Wissenschaftliche Grundlagen

Plews et al. 2012/2013 und Vesterinen et al. 2016 (HRV-gesteuertes Training) · Kiviniemi et al.
2007 · Le Meur et al. 2013 (hohe HRV bei funktioneller Überlastung, parasympathische
Überaktivität) · Flatt & Esco 2016 (Schwankung der Tageswerte) · Saw et al. 2016, Hooper &
Mackinnon 1995 (subjektive Marker) · Walsh et al. 2021 (Schlaf) · Hopkins 2000 (Rauschband,
kleinste bedeutsame Änderung) · Foster 1998 (Monotonie) · Williams et al. 2017, Impellizzeri et
al. 2020 (ACWR) · Rønnestad et al. (Blockperiodisierung) · Coggan (Form in % der Fitness) · Friel
(aerobe Entkopplung) · Seiler (Intensitätsverteilung) · Chavarren & Calbet 1999 (Trittfrequenz
und Wirkungsgrad) · Cheuvront et al. 2004 (Tagesschwankung des Körpergewichts) · Garthe et al.
2011 (Geschwindigkeit des Gewichtsverlusts) · Mountjoy et al. 2018 (Energieverfügbarkeit, RED-S) ·
Firstbeat, US 2011/0040193 A1 (Sauerstoffaufnahme aus Radleistung).

## Hinweise

- Privates Projekt, **kein Medizinprodukt** und nicht mit intervals.icu verbunden. Die Empfehlungen
  ersetzen weder Trainer noch Arzt. Bei Krankheit gilt immer: pausieren.
- Fehler und Ideen bitte als [Issue](https://github.com/Joris273/readiness-intervals/issues) melden.

## Lizenz

[MIT](LICENSE)
