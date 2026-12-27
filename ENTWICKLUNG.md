# Readiness – Entwicklung

Diese Datei beschreibt, wie man den Quellcode baut, testet, signiert und aufs Gerät bringt, wie er
aufgebaut ist und worauf man achten muss.

```
app\        Android-App (Kotlin, Jetpack Compose, Glance-Widget, WorkManager)
docs\       Screenshots, Architekturüberblick (architecture.md), Verfahren der Rad-VO2max (VO2MAX.md)
tools\      Dateiliste für die CI, Abruf von Backtest-Daten, Kalibrierung der Rad-VO2max (vo2max\)
```

---

## 1. Voraussetzungen

| Werkzeug | Version (gebaut und geprüft) |
|---|---|
| JDK | 17 (17.0.13) als `JAVA_HOME` |
| Android SDK | Platform `android-37.0`, Build-Tools 36.0.0, Platform-Tools (adb) |
| Gradle | 9.9.4 über den Wrapper im Repo (`gradlew` / `gradlew.bat`), Android Gradle Plugin 9.5.3 mit eingebautem Kotlin, Compose- und Serialisierungs-Plugin 2.2.10 |

---

## 2. App bauen

```powershell
# local.properties anlegen (einmalig pro Rechner, per .gitignore ausgeschlossen)
#   sdk.dir=C\:\\Users\\<du>\\Android\\sdk
#   readiness.signing.file=C\:\\<Pfad außerhalb des Repos>\\signing.properties   (optional)
.\gradlew.bat :app:testDebugUnitTest   # 332 Unit-Tests (3 übersprungen ohne lokale Daten: Backtest, VO2max-Gegenprobe)
.\gradlew.bat :app:assembleDebug       # -> app\build\outputs\apk\debug\app-debug.apk
.\gradlew.bat :app:assembleDemo        # Demo mit synthetischen Daten, eigene Kennung
.\gradlew.bat :app:assembleCanary      # Probe-Build: R8 wie im Release, eigene Kennung, Demo-Daten
.\gradlew.bat :app:assembleRelease     # R8-verkleinert (rund 2 MB); braucht signing.properties
```

**AGP 9 und R8:** `gradle.properties` setzt `android.r8.strictFullModeForKeepRules=false`. Mit der
strengen Auslegung entfernt R8 den Standardkonstruktor der WorkManager-Datenbank
(`WorkDatabase_Impl`), und der Release-Build stürzt beim Start ab.

**R8 und der Probe-Build:** Das Release wird mit R8 verkleinert. Fehler daraus zeigen sich erst
zur Laufzeit, und der heikelste Fall sind die verschlüsselten Einstellungen (Tink, Regel in
`app\proguard-rules.pro`): scheitert ihr Öffnen, ist der API-Key nicht mehr lesbar. Deshalb vor
jedem Release `app-canary.apk` installieren (`com.readiness.app.canary`, neben der echten App),
zweimal starten und mit `adb logcat -s Readiness` prüfen, dass keine Warnung zu den Einstellungen
erscheint. Erst dann das Release über die echte App installieren.

**Signatur:** Der Schlüssel liegt nicht im Repository. `local.properties` verweist mit
`readiness.signing.file=<Pfad>\signing.properties` auf eine Datei außerhalb des Repos. Diese enthält
`readiness.keystore`, `readiness.keystore.password`, `readiness.key.alias` und
`readiness.key.password`. Fehlt sie, wird mit dem Standard-Debug-Schlüssel des Rechners signiert.

**Eigene Builds:** Eine anders signierte APK lässt sich nicht über die Release-Version installieren.
Android verlangt dann erst die Deinstallation, und dabei gehen API-Key, Einstellungen und der
Kraftdaten-Cache verloren.

> Die Releases sind mit diesem Zertifikat signiert (SHA-256):
> `9a86b60977921d41dd1a2ecb605e17a20aea5647a78afb6fa1d23cade642cf33`
> Prüfen lässt es sich mit `apksigner verify --print-certs readiness-4.5.apk`.

**CI (GitHub Actions):** Prüft zuerst die Dateiliste (`tools/expected-files.txt`), kompiliert, führt
die Tests aus und baut die APK. Mit den Repository-Secrets `READINESS_KEYSTORE_B64`,
`READINESS_KEYSTORE_PASSWORD`, `READINESS_KEY_ALIAS` und `READINESS_KEY_PASSWORD` signiert sie mit
dem Release-Schlüssel, sonst mit einem Wegwerf-Debugschlüssel.

**Dateiliste:** Jede neu angelegte oder gelöschte `.kt`-Datei unter `app/src` muss in
`tools/expected-files.txt` nachgeführt werden, sonst bricht der erste CI-Schritt ab. So fallen beim
Hochladen liegengebliebene Dateien einer Vorversion sofort auf.

**Versionen:** `versionCode` und `versionName` stehen in `app\build.gradle.kts`. Jedes Update braucht
einen höheren `versionCode`.

### Bekannte Fallen beim Bauen (Windows)
- **Gradle sperrt `app\build`** („Unable to delete directory“ oder `AccessDeniedException`).
  Abhilfe: `.\gradlew.bat --stop`, dann `app\build` löschen und noch einmal bauen. Trifft es nur
  `app\build\test-results`, genügt es, diesen Ordner zu löschen.
  `org.gradle.vfs.watch=false` steht schon in `gradle.properties`.
- **Ein fehlgeschlagener Build hinterlässt die alte APK.** Vor jedem `adb install` den Zeitstempel der
  APK prüfen — oder die Version: `aapt2 dump badging app-debug.apk | findstr versionName`. Build
  und Installation nie in einer Zeile verketten, ohne das Build-Ergebnis abzufragen.

---

## 3. Aufs Gerät bringen und prüfen

```powershell
$adb = "$env:USERPROFILE\Android\sdk\platform-tools\adb.exe"
& $adb install -r app\build\outputs\apk\debug\app-debug.apk
& $adb shell dumpsys package com.readiness.app | findstr versionName
& $adb logcat -d -s Readiness            # geschluckte Fehler der Daten- und Repo-Schicht
& $adb logcat -d -b crash
```

Die Demo (`com.readiness.app.demo`) installiert sich **neben** der echten App und rechnet mit einem
synthetischen Athleten (`repo/DemoData.kt`). Sie braucht keinen API-Key und eignet sich für
Screenshots und zum Ausprobieren.

---

## 4. Tests

Die Domäne (`app\src\main\java\com\readiness\app\domain\`) ist reines Kotlin ohne Android und
vollständig durch Unit-Tests abgedeckt (`app\src\test\…`).

| Test | Prüft |
|---|---|
| `MonteCarloTest` | Fehlalarm- und Erkennungsquote auf 500 verrauschten Reihen: unauffällige Tage < 8,5 % nicht GRÜN (gemessen 5,8 %), < 1 % ROT; nach hartem Tag < 37 % nicht GRÜN (gemessen 32,2 %), < 5 % ROT; echte Suppression ≥ 85 % erkannt (gemessen 88,4 %); kleiner Effekt (−1 SD × 7 T.) Trend-Erkennung ≥ 53 % als Wächter (gemessen 58,6 %), Fehlalarm < 3,5 %. Dazu dieselben Fragen mit autokorrelierten Tagen (ρ = 0,4): gemessen 12,4 % nicht GRÜN, als Wächter unter 16 %, Suppression ≥ 82 % (gemessen 85,6 %) |
| `ProgressionTest` | Formaufbau: Scheinfortschritt aus Rauschen < 10 %, echte Verbesserung ≥ 80 % erkannt; Versuchserkennung, Rollen-Versatz, Intensitäts- und Fensterbereinigung, Familienbilanz |
| `CrossCheckTest` | HRV-Trend (auch im Teilscore), akuter Einbruch, hohe HRV unter Last, Form relativ zur CTL, Störfaktoren |
| `LoadHistoryTest` | Zonenparser, harte Reize, Serien, Monotonie, ACWR |
| `MissingDataTest` | fehlende, veraltete und ungültige Werte, Mindestdatenlage, Schlaf, Ruhepuls, Tageseintrag ohne HRV |
| `TorqueCacheTest` | Kraft-Cache: ein Stream-Abruf je Einheit, Drehmomentarbeit in jedem Auswertungspfad, gescheiterte Abrufe, FTP-Änderung |
| `WeightTest` | Körpergewicht: echte Wiegetage, Trend, akuter Abfall und schneller Verlust (Fehlhinweise bei reinem Rauschen < 5 % bzw. < 2 %), keine Wirkung auf Score und Ampel |
| `CyclingVo2maxTest`, `Vo2maxRepositoryTest`, `Vo2maxSnapshotTest` | Rad-VO2max: Rechenkern an nachrechenbaren Fahrten (Pausen, Rollphasen, Aussetzer), jede Fahrt genau einmal, Netzfehler, fehlende Angaben, Prüfung der HFmax am ungekappten Puls, Kachel und Texte, Stand aus Version 4.4 lesbar |
| `Vo2maxParityTest` | Kotlin gegen die Python-Referenz auf echten Fahrten, höchstens 0,1 Unterschied (übersprungen ohne lokale Daten) |
| `SubjectiveTest`, `ScoreFunctionsTest`, `StreamsTest`, `ScoreHistoryTest`, `AtomicWriteTest`, `SnapshotTextTest`, `WidgetTextTest` | Teilfunktionen |
| `BacktestTest` | echte Daten Tag für Tag (übersprungen ohne Daten) |

**Schwellen ändern:** Die Schwellen und Gewichte der Regeln stehen in `domain\ScoringParams.kt`.
Nicht dort stehen die Kurvenformen der Teilscores (`ScoreEngine.scoreForm`, `scoreHrv`,
`scoreSleepDeficit` …) und einzelne Fenster, etwa die Tage 0 bis 10 in `LoadHistory.kt` oder die
28-Tage-Blöcke der HRV-Chronik in `Progression.kt`. Sie sind dort als Literale zu ändern. Danach immer
`MonteCarloTest` und `ProgressionTest` laufen lassen. Die dortigen Grenzen sind die Abnahmekriterien.

**Backtest auf eigenen Daten:** Die Quelle ist eine JSON-Datei mit `wellness` und `activities` im
intervals.icu-Format. Sie wird über die Umgebungsvariable `READINESS_RAW` mit ihrem Pfad angegeben.
Ohne die Variable wird der Test übersprungen. Jeder Tag wird nur mit Daten bis zum Vortag bewertet;
Einheiten des Tages zählen nicht.

```powershell
.\tools\fetch-backtest-data.ps1 -ApiKey <intervals.icu API-Key> -Out <Pfad außerhalb des Repos>\backtest.json
$env:READINESS_RAW = "<Pfad außerhalb des Repos>\backtest.json"
gradle :app:testDebugUnitTest --tests '*BacktestTest*' -i
```

Die Datei gehört außerhalb des Repositorys und wird nicht eingecheckt. `backtest*.json` und
`raw*.json` sind per `.gitignore` ausgeschlossen, denn die Daten enthalten persönliche
Gesundheitsdaten. Der Backtest ist eine Kalibrierhilfe, keine Prüfung.

**Rad-VO2max neu kalibrieren:** Werkzeuge in `tools\vo2max\`, Anleitung und Herkunft jedes Parameters in
[docs/VO2MAX.md](docs/VO2MAX.md). Alle Daten dafür bleiben im ignorierten Ordner `Daten\`.

---

## 5. Aufbau der App

| Datei (`app\src\main\java\com\readiness\app\`) | Aufgabe |
|---|---|
| `domain\ReadinessEngine.kt` | Setzt die Schritte zusammen, reine Funktion |
| `domain\MetricsBuilder.kt` | Tageskennwerte: HRV-Band und -Trend, Ruhepuls, Schlaf, Befinden, Form, ACWR |
| `domain\ScoreEngine.kt` | Teilscores, Gesamtwert, limitierende Faktoren, Ampel |
| `domain\LoadHistory.kt` | harte Reize, Serien, Qualitätstage, Monotonie, Belastungsabzug |
| `domain\Progression.kt`, `EffortQuality.kt` | Formaufbau: Dosis gegen Antwort, Maximalversuche |
| `domain\BodyWeight.kt` | Körpergewicht: relative Leistung, Trend, Hinweise — kein Teil des Scores |
| `domain\Streams.kt` | Roh-Streams: 1-Hz-Raster, Artefakte, Kraftfenster |
| `domain\CyclingVo2max.kt` | Rad-VO2max: Fahrt, Verlauf, Güte — kein Teil des Scores, Parameter stehen in der Datei |
| `domain\ScoringParams.kt` | Schwellen und Gewichte der Regeln (Kurvenformen und einzelne Fenster stehen in den Auswertungsdateien) |
| `domain\Reasons.kt` | Entscheidungen als Codes |
| `data\SnapshotMapper.kt` | **alle** Texte der App |
| `data\…Store.kt`, `AtomicWrite.kt` | Caches, atomar geschrieben |
| `repo\ReadinessRepository.kt` | Orchestrierung, eine Instanz je Prozess, Mutex |
| `repo\IcuRepository.kt`, `IcuMapper.kt`, `TorqueRepository.kt` | Abruf und Übersetzung |
| `repo\Vo2maxRepository.kt` | neue Radfahrten für die VO2max finden, je einmal auswerten, HFmax prüfen |
| `repo\DemoData.kt` | synthetischer Athlet für den Demo-Build |
| `ui\`, `widget\`, `work\` | Oberfläche, Homescreen-Widgets, Hintergrundläufe |

**Regeln beim Ändern:**
- Die Domäne erzeugt keine Texte. Neue Befunde bekommen einen Code in `Reasons.kt` und ihren Satz
  im `SnapshotMapper`.
- Maximum-Marker (Kraft, eFTP) brauchen einen Maximalversuch. Ein Anstieg zählt immer, ein
  Rückgang nur mit Versuch (`EffortQuality`).
- Entschieden wird über Trends und bestätigte Befunde, nicht über einzelne verrauschte Tageswerte.
- Jeder Auswertungspfad muss denselben Tag gleich bewerten. Was die Bewertung braucht (etwa die
  Drehmomentarbeit), gehört in den Cache und nicht in einen Abruf, der nur in manchen Läufen
  stattfindet (`TorqueCacheTest`).
- Kommt ein Feld in `WellnessDto`, `ActivityDto` oder `SportSettingsDto` hinzu, `RawBundle.SCHEMA`
  erhöhen: der Rohdaten-Cache enthält nur, was die Modelle beim Abruf kannten, und gälte sonst
  nach dem Update noch stundenlang als aktuell.
- Der Morgenlauf plant sich selbst neu (`Scheduler.scheduleDaily` am Ende jedes Laufs) und wird
  sonst nur aus der `MainActivity` geplant, nie aus `Application.onCreate`.
