# Architektur readiness-app

Native Android-App (Kotlin, Jetpack Compose), Datenquelle ausschließlich die intervals.icu-REST-API.
Paketwurzel: `app/src/main/java/com/readiness/app/`.

## Schichten
| Schicht | Inhalt | Ort |
|---|---|---|
| UI | ein Bildschirm (`DashboardScreen`), zwei Dialoge, Detailansicht Rad-VO2max (`Vo2maxUi`), Canvas-Diagramme, `ReadinessViewModel` (StateFlow) | `ui/` |
| Widget | Glance, zwei Widgets, lesen nur `snapshot.json` | `widget/` |
| Hintergrund | WorkManager: `DailyWorker` (06:30, Benachrichtigung), `WidgetRefreshWorker` (6 h) | `work/Workers.kt` |
| Repository | Prozess-Singleton `ReadinessRepository` mit Mutex, Roh-Cache 4 h / 15 min | `repo/` |
| Daten | OkHttp, kotlinx.serialization, EncryptedSharedPreferences, JSON-Dateien (atomar) | `data/` |
| Domäne | reines Kotlin ohne Android, Schwellen in `ScoringParams` | `domain/` |

## Datenfluss
`IcuClient` (Wellness, Aktivitäten, Sporteinstellungen, Streams je Einheit) → `RawBundle` (`raw.json`)
→ `IcuMapper` → `TorqueRepository` (Stream-Kennwerte, `torque.json`) → `ReadinessEngine.evaluate`
(`MetricsBuilder` → `LoadHistoryAnalyzer` → `ScoreEngine` → `ProgressionAnalyzer`) → `SnapshotMapper`
(alle Texte) → `snapshot.json` → UI und Widget.

Daneben, ohne Verbindung zum Score: `Vo2maxRepository` (Fahrtenliste und Streams → `CyclingVo2max` →
`vo2max.json`) → `SnapshotMapper.vo2max` → `Snapshot.vo2max` → Kachel und Detailansicht. Fahrten an der HFmax holen
zusätzlich `raw_heartrate`. Verfahren, Parameter und Neukalibrierung: `docs/VO2MAX.md`, Referenz in Python:
`tools/vo2max/`.

## Feste Regeln
- Domäne liefert nur Codes (`domain/Reasons.kt`), Texte entstehen in `data/SnapshotMapper.kt`.
- CTL/ATL werden nicht selbst gerechnet, sondern aus der Wellness-Reihe übernommen.
- Jeder Auswertungspfad (voller Abruf, Widget-Lauf, Neuauswertung) muss denselben Tag gleich bewerten.
- Neues Feld in einem API-Modell → `RawBundle.SCHEMA` erhöhen.
- Schwellen nur zusammen mit `MonteCarloTest` / `ProgressionTest` ändern.
- **Rad-VO2max** fließt nie in den Score ein. Sie hat ein eigenes Fahrten-Modell (`RideDto`), damit neue Felder
  `RawBundle.SCHEMA` nicht berühren. Neue Fahrten erkennt sie an den vorhandenen Rohdaten, nur dann geht sie ins
  Netz. Den Stream einer neuen Fahrt teilt sie sich mit den Kraftdaten (`RecentStreams`). Rechnung ändern heißt:
  `method.py` und `CyclingVo2max.kt` gemeinsam, `VERSION` erhöhen, `Vo2maxParityTest` laufen lassen.
  Geeicht wird am Rechenweg von Garmin bei gleicher HFmax und gleichem Gewicht, nie an der damaligen Anzeige: Dort
  steckt eine falsche HFmax mit drin. Im Morgenlauf läuft sie zuletzt, nach Widget und Meldung.
- `/Daten/` (Garmin-Export, Zwischenstände, Ergebnisse) ist ignoriert und bleibt lokal; nichts daraus gehört in
  Code, Tests oder Doku außer den abgeleiteten Parametern.
- Neue oder gelöschte `.kt`-Dateien in `tools/expected-files.txt` nachführen (CI).
- Morgenlauf: `Scheduler.ensureDaily` (KEEP) nur aus `MainActivity`, damit das Öffnen der App einen
  wartenden Lauf nicht verschiebt; `Scheduler.scheduleDaily` (UPDATE) nur vom Lauf selbst nach dem Abschluss.
  Morgenlauf nie aus `Application.onCreate` planen.
- Hauptzahl ist der Basiswert (`Snapshot.score` = `baseScore`) in Ring, Widgets und Benachrichtigung; der
  Belastungsabzug (`deduction`) erscheint nur als „Belastung −n“, wenn er > 0 ist.
- Datumstexte ausschließlich über `data/DateText.kt` (TT.MM. / TT.MM.JJJJ, „heute/gestern“, Stand-Hinweise).
- Fehlertexte für Anzeige über `ui/UiTexts.kt` (`loadErrorText`); Rohmeldungen bleiben im Log.
- „Heute“ für Abruf, Cache-Tag und Auswertung kommt aus `data/AthleteClock` (Zeitzone des
  Athletenprofils, gemerkt in `MetaStore.athleteZone`). `LocalDate.now()` steht nur noch als
  Parameter-Vorgabe im Rechenkern und beim Vergleich „Stand von heute?“ in UI und Widgets (dort wird ein
  Zeitstempel gegen den Gerätetag gelesen, das ist in sich stimmig).
- Athletenwechsel: maßgeblich ist die Kennung aus dem Athletenprofil (`RawBundle.athleteId`,
  `MetaStore.athleteId`). Nur ein ANDERER Athlet verwirft Verlauf, Kraft-Cache und Tageseinträge
  (`ReadinessRepository.forgetAthleteData`); ein neuer Schlüssel verwirft nur die Rohdaten. Neue
  athletenbezogene Caches dort ergänzen.
- Lesefehler bei Verlauf, Nickerchen, Störfaktoren: Kopie als `.bad`, nie stilles Leeren. Eine
  Stream-Antwort unbekannter Form ist ein Fehlschlag, kein Leerergebnis (`StreamParser`).
- Verschlüsselter Speicher nicht herstellbar → Notbetrieb nur im Arbeitsspeicher (kein Schlüssel im
  Klartext auf der Platte), Kennzeichen `MetaStore.settingsLost`, Banner in der App, Meldung im Morgenlauf.
- Kraftdaten nachladen: `torqueBatch` (nur Streams) und `evaluateCurrent` (Auswertung) getrennt;
  Zwischenauswertung in der App nur alle 5 Schritte, im Morgenlauf einmal am Ende.
- Morgenwert im Verlauf nur mit einer Messung von heute (`ScoreHistory.morningRecordAllowed`).
- Widget-Lauf nur mit platziertem Widget; er nutzt Rohdaten bis 4 h wieder.
- Benachrichtigungsfrage nur einmal und mit Erklärung (`ui/NotifPermission.kt`, Kennzeichen in
  unverschlüsselten `ui_flags`); danach nur über die Zeile in den Einstellungen.
- Zahlen in Texten mit `Locale.GERMANY` formatieren (Komma), Eingaben lesen beide Schreibweisen.
- **Planlast:** intervals.icu trägt für HEUTE und die Folgetage die Last der geplanten Kalendereinheiten in
  `ctlLoad` ein und prognostiziert CTL/ATL damit; erst nach dem Hochladen steht dort die echte Last.
  Deshalb: `DayLoads.byDate(…, today)` nimmt die Wellness-Last nur für Tage vor heute, CTL-Vergleiche
  nutzen den Vortag, der heutige Diagrammpunkt wird aus dem Vortag fortgeschrieben. Tests und Backtest
  müssen die heutige Zeile MIT Planlast prüfen (`CrossCheckTest.geplanteEinheitIstNichtErledigt`).
- „Einheit erledigt“ (`LoadHistory.trainedToday`): Mindestlast ODER Rad-/Laufeinheit ab
  `LoadParams.doneMinMovingSec`; die Belastungsregeln (Serie, harter Tag) bleiben an der Mindestlast.

## Build und Tests
Seit 18.12.2026 (Version 4.4): compileSdk/targetSdk 37 (Android 17), minSdk 26, AGP 9.5.3 mit eingebautem
Kotlin (Compose- und Serialisierungs-Plugin 2.2.10, das Plugin `kotlin-android` entfällt, das JVM-Ziel folgt
`compileOptions`), Gradle 9.9.4 über den Wrapper (`gradlew.bat`, frisch erzeugt; CI ebenfalls über den Wrapper),
JDK 17 zum Bauen (Gradle 9.9 liefe auch auf JDK 25), Compose-BOM 2024.12.01.
`android.r8.strictFullModeForKeepRules=false` (gradle.properties): die neue strenge R8-Auslegung von AGP 9 ließ
den Probe-Build abstürzen (WorkManager-Datenbank per Reflection, Konstruktor entfernt). Erst entfernen, wenn
Probe-Build UND ein Hintergrundlauf damit funktionieren.
Build-Typen debug, demo, canary, release (R8).
Die APK enthält eine native Bibliothek (`libandroidx.graphics.path.so` aus Compose), 16-KB-ausgerichtet.
Tests: JVM-Unit-Tests (`:app:testDebugUnitTest`), keine UI-Tests. `Vo2maxParityTest` und `BacktestTest` brauchen
lokale Daten und werden sonst übersprungen.

Der Debug-Build wird in der CI (Umgebungsvariable `CI=true`) nie mit dem Release-Schlüssel signiert;
mit Signier-Secrets baut die CI zusätzlich die Release-APK.

## Modellentscheidungen aus dem Audit (Dezember 2026)
- **HRV-Trend:** Referenz, 7-Tage-Fenster, Wochenmittel und CV werden mit DENSELBEN Ausreißergrenzen
  bereinigt (`Stats.outlierBounds`, `MetricsBuilder.cleaned/robustMean`). Bleiben im Fenster zu wenige
  Werte, entscheidet der Median der unbereinigten Werte. Schalter nur für Vergleichsrechnungen:
  `HrvParams.trendOutlierFilter`. Schwelle `trendSd` bleibt 0,75 (0,60 geprüft und verworfen).
- **Tageslast:** `DayLoads.byDate` — `ctlLoad` der Wellness-Reihe (`WellnessDay.load`) geht vor der
  Summe der Einheiten; eine Quelle für Serie, Monotonie, ACWR, Wochenlasten und Diagramm.
- **Serie:** zählt Belastungstage (≥ `streakShareCtl` × CTL oder Qualitätsreiz) seit dem letzten
  Ruhetag; lockere Tage zählen nicht und unterbrechen nicht.
- **Ruhetag:** `forceRest` (Rot) nur mit bestätigtem HRV-Alarm; Serie oder monotone Überlast allein
  ergeben `restDayDue` (Gelb).
- **eFTP:** je Einheit `icu_pm_ftp` (`ActivityDto.eftpValue`; `icu_eftp` liefert die API nicht),
  aktuelle eFTP aus `wellness.sportInfo[type=Ride].eftp`, erst danach die Einheiten der letzten 42 Tage.
- **Formaufbau:** `DELOAD_WORKS` nur bei steigender Antwort; `LOAD_DOWN_HOLDING` (weniger Last,
  Marker unverändert) und `RESPONSE_DOWN` (gleiche Last, Antwort fällt) sind eigene Urteile.
- **Tageseintrag:** Störfaktor am HRV-Messtag (`entryDate`), Nickerchen immer am Auswertungstag (`napDate`).
- **Stand:** `Snapshot.updatedAt` ist der Abrufzeitpunkt der Rohdaten (`RawBundle.savedAt`), nicht der
  Zeitpunkt der Auswertung. `reevaluate` rechnet ohne Netz aus jedem vorhandenen Cache.
- **Netz:** `callTimeout` 60 s; HTTP 429 wird einmal mit kurzem `Retry-After` wiederholt, sonst beendet
  es den Stream-Lauf; ein gescheiterter Abruf von heute/gestern wird frühestens nach 10 min wiederholt.

### Zweite Runde (Version 4.3)
- **Form-Rot:** Form unter `FormParams.redBelowPct` ist nur mit bestätigendem Messwert Rot
  (`ScoreEngine.measuredFatigue`: HRV-Trend/-Einbruch, erhöhter Ruhepuls, Befinden, schlechter Schlaf),
  sonst Gelb mit `FORM_DEEP_UNCONFIRMED`. Dasselbe gilt für das Limit aus dem Form-Teilscore.
  Schalter für Vergleichsrechnungen: `FormParams.redNeedsCorroboration`.
- **Hohe Form:** kein Punktabzug mehr über +25 %, nur der Hinweis `FORM_VERY_HIGH`.
- **Form-Alter:** `Metrics.formAgeDays`; älter als `FormParams.staleAfterDays` → Komponente nicht bewertet.
- **Sättigungsmuster:** HRV-7-Tage-Mittel unter dem Band UND 7-Tage-Mittel des Ruhepulses
  (`Metrics.rhrWeekZ`) ≤ −`HrvParams.lowRhrLowZ` → `hrvLowRhrLow`, Hinweis statt Deckel. Bewusst das
  Wochenmittel: mit dem Tageswert des Ruhepulses sank die Erkennung echter Absenkungen in der
  Simulation um rund 10 Punkte.
- **Infektmuster:** HRV ≤ −1,5 SD und Ruhepuls ≥ +1,5 SD an zwei Morgen in Folge → `INFECTION_PATTERN`,
  höchstens Gelb. Als Eintagesregel unbrauchbar (solche Einzelnächte sind häufig).
- **Schlaf:** Dauer über die Defizitkurve `ScoreEngine.scoreSleepDeficit` (−1 h 80, −2 h 50, −3 h 25);
  Dauer zu Uhren-Score 70 : 30 (`SleepParams.durationShare`), weil der Uhren-Score Dauer und nächtliche
  HRV schon enthält.
- **ACWR:** gekoppeltes EWMA 7/28 Tage (Standarddefinition); nur Orientierung, kein Gate.
- **Rampe:** `Metrics.ramp7` = CTL-Änderung der letzten 7 abgeschlossenen Tage (wie `rampRate`), zusätzlich
  zum Fenstermittel in der Formaufbau-Zeile „Belastung“.
- **Großer Umfangstag:** dieselbe Regel wie nach hartem Tag — die Marker entscheiden
  (`VerdictParams.bigDayMarkersDecide`), Hinweis `BIG_DAY_RECOVERED`.
- **Morgenlage:** Qualitätsserie und Schwellen aus Daten bis gestern (`LoadHistory.qualityStreakMorning`,
  CTL der Form-Zeile); die heutige Einheit ändert `recommendation.morning` nicht.
- **Verworfen:** Referenzfenster vom 7-Tage-Fenster entkoppeln (`HrvParams.refGapDays` bleibt 0) — im
  Vergleichslauf mehr Fehlalarme ohne Gewinn. Der Parameter bleibt für Vergleichsrechnungen.

### Plan und Leistungstest (Version 4.3, 10.12.2026)
- **Maximalbeleg (A1):** `EffortQuality.maxEffortPossible` — nach Plan gefahrene Einheiten
  (`Session.planned` aus `paired_event_id`) sind keine Maximalversuche, Rennen (`race`) immer. Gilt für
  eFTP und Kraftdauern. `Progression.daysSinceTest` nennt den letzten möglichen Test.
  Vergleich zweier Maxima nur mit Grenze auf der tragenden Seite: Rückgang braucht einen Maximalversuch im
  aktuellen, Anstieg einen im älteren Zeitraum (`suppressedNoAttempt` / `suppressedNoPrevAttempt`,
  `eftpSuppressedNoPrevAttempt`). Die frühere Regel „ein Anstieg zählt immer“ ist damit aufgehoben.
- **Puls bei gleicher Leistung (A2):** `Streams.steadyBlocks` speichert gleichmäßige Blöcke (≥ 4 min,
  ±6 %) mit Puls der zweiten Hälfte im Kraft-Cache (`TorqueEntry.sb`, Cache-Version 5). Marker
  `HR_AT_POWER` in der Familie AEROBIC (zählt nicht zusätzlich zur aeroben Effizienz); Parameter
  `ProgressionParams.hrp*`.
- **Testhinweis (A3):** `NoteCode.TEST_DUE` an grünen Tagen ohne Training, wenn der letzte Test länger als
  `EffortParams.testDueDays` zurückliegt und heute keine lockere Planeinheit ansteht.
- **Planhinweis (B):** `IcuClient.events` (heute und morgen, `RawBundle.events`, Stand 5) →
  `IcuMapper.toDomain` → `PlannedWorkout`; `PlanAdvisor.classify` nutzt dieselben Zonenregeln wie
  gefahrene Einheiten, `PlanAdvisor.advise` bewertet gegen die Morgenampel und die Belastungshistorie
  (`PlanFit`, `PlanReason`, `PlanAlternative`). Nur lesend, der Kalender wird nie verändert.

### Befinden (18.12.2026)
- **Erster Schreibzugriff der App** (bewusst eingeführt, nur diese Felder): `IcuClient.putWellness` →
  `PUT /athlete/{id}/wellness/{date}`, nur die Felder aus `IcuClient.WRITABLE_WELLNESS` (fatigue, soreness,
  stress, mood, motivation, injury). Laut OpenAPI ändert der Aufruf nur die mitgeschickten Felder.
  `sleepQuality` schreibt die App nie (das ist bei intervals.icu der Uhren-Schlafscore in Stufen).
- **Ablage und Abgleich:** `SecurePrefs.subjectiveByDay` (`SubjectiveRecord`, 400 Tage). Ein Eintrag gilt
  lokal sofort (`SubjectiveOverlay` vor `IcuMapper`), wird sofort gesendet und sonst vor dem nächsten Abruf
  nachgesendet (`ReadinessRepository.syncPendingSubjective`). Nach der Übertragung hat intervals.icu das
  letzte Wort (Änderungen im Web-Kalender gewinnen).
- **Skala:** 1 = bestens … 4 = schlecht für alle Items (an `sleepQuality` gegen den Schlafscore belegt).
- **Bewertung:** Befindens-Index ohne Beschwerden (`SubjectiveEntry.wellbeing`); Beschwerden ab
  `SubjectiveParams.injuryCapAt` → `NoteCode.INJURY_REPORTED`, kein Grün.
- **Verlauf:** `SubjectiveTrends` (Woche gegen die 35 Tage davor, anhaltend 5 von 7, über zwei Wochen 10 von
  14, Kombinationen, Müdigkeit bei Form im Plus, anhaltende Beschwerden); Anzeige `ui/Wellbeing.kt`.
- **Erinnerung:** `WellbeingReminderWorker` (OneTime, plant sich per APPEND_OR_REPLACE selbst neu), Uhrzeit
  `SecurePrefs.wellbeingReminderTime` (Vorgabe 09:30), nur ohne heutigen Eintrag; Antippen öffnet die Abfrage
  (`MainActivity.EXTRA_OPEN_WELLBEING`).

### Rad-VO2max (Version 4.5, 27.12.2026)
Verfahren, Herkunft jedes Parameters und Genauigkeit stehen in `docs/VO2MAX.md`. Hier nur, was den Aufbau betrifft:
- **Eichung:** `CyclingVo2max.OFFSET`/`SLOPE` stammen aus dem Vergleich mit Garmin bei gleicher HFmax und gleichem
  Gewicht. Gerechnet wird immer mit den Angaben aus intervals.icu. Die App soll richtige Werte zeigen, nicht eine
  frühere Geräteanzeige fortsetzen.
- **Eine HFmax für den ganzen Verlauf:** Ausgewertet und gespeichert wird mit der HFmax zum Datum der Fahrt, gezeigt
  wird alles auf der heutigen Rad-Sporteinstellung (`CyclingVo2max.result` → `atHrMax`). Eine neue HFmax ist eine
  bessere Messung und darf keinen Sprung im Verlauf erzeugen.
- **Prüfung der HFmax:** intervals.icu kappt den Puls an der hinterlegten HFmax. Den Sensor nennt die API nicht, daher
  zählen nur Fahrten mit Leistungsdaten (fast nie Handgelenk), und die App bittet nur um Prüfung (`maxHrCheck`).
- **Speicher:** `vo2max.json` hält je Fahrt Rohwert, Gewicht, HFmax und Status. Die Eichung wirkt erst beim Anzeigen;
  ändert sie sich, stimmt der ganze Verlauf ohne neuen Abruf. Eine andere `VERSION` verwirft die Datei.
- **Ablauf:** Neue Fahrten erkennt `Vo2maxRepository` an den vorhandenen Rohdaten. In der App füllt das ViewModel den
  Verlauf in Schritten zu sechs Fahrten, im Morgenlauf `evaluateNewRides` nach Widget und Meldung, höchstens drei Minuten.
- **Anzeige:** Kachel und Diagramm runden dieselbe gespeicherte Zahl (vier Nachkommastellen), sonst weichen sie um 0,1 ab.
- **Verworfen:** freie Regression je Fahrt und über Fahrten, Ein-Punkt-Formel, 3-min-Untergrenze, Median,
  Kalman-Filter (praktisch gleich genau, aber komplizierter), Korrektur zwischen draußen und drinnen (nicht belegt).

## Gerätetest (Testgerät mit Android 17 / HyperOS 4.0)
Gemessen am 2026-12-09: Android 17 (SDK 37), HyperOS 4.0, 1220 × 2656 px bei Dichte 520 →
**375 × 817 dp** (schmaler als aus den Herstellerangaben gerechnet). Erledigt: Canary (R8) zweimal ohne
Log-Warnung, Release startet, heller Systemmodus (Statusleiste lesbar), Schriftskala 1,0 / 1,5 / 2,0
am Score-Ring, Morgenlauf geplant (seit 18.12. 06:30). Eigenheiten des Geräts:
- HyperOS erteilt `POST_NOTIFICATIONS` beim ersten Start selbst; die Erklärung erscheint dort nicht.
- Autostart ist für die App zunächst gesperrt (`MIUIOP 10008: ignore`), die App steht nicht auf der
  Akku-Ausnahmeliste → der Morgenlauf hängt an den beiden Schaltern in den Einstellungen der App.
- `adb shell input` und `pm clear` verlangen „USB-Debugging (Sicherheitseinstellungen)“. Ohne diesen
  Schalter gehen nur Installieren, Starten, Bildschirmfotos, Logs, `cmd uimode`, `settings put system font_scale`.

Noch offen (braucht Eingaben am Gerät): erster Start (Erklärung zur Benachrichtigung,
einmalig), Einstellungsdialog mit Tastatur und Drehung, Schriftgröße 1,0 / 1,5 / 2,0 (Score-Ring,
Diagrammachsen, Kacheln gleich hoch), heller und dunkler Systemmodus (Statusleiste), Wischen über die
Diagramme (Seite scrollt), Ziehen zum Aktualisieren (Indikator unter der Statusleiste), Formaufbau-Zeilen,
beide Widgets (Größen bis 110 dp Höhe, Stand „gestern“), Benachrichtigung antippen, Morgenlauf über Nacht,
HyperOS-Schaltfläche zu Akku/Autostart, Rückkehr aus dem Hintergrund (Neuladen), Kraftdaten-Nachladen
bis zum Ende, Tageseintrag mit Nickerchen.
