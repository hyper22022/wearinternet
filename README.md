# WearInternet

Vollwertiger Webbrowser für **Wear OS** (Zielgerät: Samsung Galaxy Watch 9) auf Basis von **GeckoView** – der Engine von Firefox.

## Funktionen

| Bereich | Umsetzung |
|---|---|
| Engine | GeckoView (Firefox 162), Release-Kanal |
| Scrollen | Frei in alle Richtungen per Touch; **Lünette/Drehkrone** scrollt senkrecht oder (umschaltbar) waagerecht – flüssig über Geckos eigenes (asynchrones) Scrollen, auch wenn die Seite gerade rechnet; Tempo einstellbar |
| Zoom | Zwei-Finger-Zoom und **Doppeltipp-Zoom**, auf **allen Seiten erzwungen** (wie „Zoom auf allen Websites“ in Firefox) |
| Swipe-Lock | Wischen vom Rand schließt den Browser nicht (kollidiert sonst mit waagerechtem Scrollen). Zurück = untere Taste der Uhr oder Menüknopf lange drücken |
| Ansicht | **Desktop-Ansicht als Standard** (alle Seiten wie am PC, im Menü oder in den Einstellungen abschaltbar), „Text vergrößern“ für Desktop-Seiten, Schriftgröße, optionale Seitenbreite (320/360/412 px), Rand für die runde Anzeige (Standard „Ganz sichtbar“: die Seite liegt komplett im Kreis, nichts wird abgeschnitten), dunkle Seiten bevorzugt (OLED) |
| Erweiterungen | **uBlock Origin fest eingebaut**; weitere von Mozilla signierte Erweiterungen von addons.mozilla.org (Seite öffnen und „Zu Firefox hinzufügen“ tippen, oder Kurzname eingeben). Popups, Optionsseiten und Erweiterungs-Tabs werden angezeigt; Popups mit fester Breite (z. B. Bitwarden) starten in 400 px Breite und werden verkleinert statt abgeschnitten; mit **−/+** lässt sich die Größe pro Erweiterung anpassen. Updates 1× täglich |
| Links aus anderen Apps | App ist als Browser registriert (`http`/`https`), z. B. für **LinkDash**; auch als Standardbrowser wählbar |
| Suche | DuckDuckGo Lite (Standard, sehr schnell), DuckDuckGo, Startpage, Brave, Ecosia, Qwant, Google, Bing; Eingabe per Tastatur oder Sprache |
| Downloads | Nach Rückfrage in den Android-Ordner **„Download“**; Menü → Downloads zeigt die letzten (öffnen, aus der Liste nehmen, löschen) |
| Eingabe | Option **„Tastatur erst beim 2. Tipp“** (Standard an): Der erste Tipp wählt das Feld – Auswahllisten von Erweiterungen wie Bitwarden bleiben sichtbar –, der zweite öffnet die Tastatur |
| Tabs | **Tabverwaltung** (Menü → Tabs): wechseln, schließen, neu. Links aus anderen Apps und „neues Fenster“-Links öffnen einen neuen Tab; „Zurück“ auf dessen erster Seite schließt ihn wieder. Nur der sichtbare Tab ist geladen – die anderen kosten weder Akku noch Speicher |
| Lesezeichen & Verlauf | Lokal, Verlauf abschaltbar, privater Modus |
| Akku | Seite pausiert sofort, wenn die App nicht sichtbar oder das Display aus ist (keine Timer, kein Rendern, Medien angehalten); nach einstellbarer Zeit (Standard 5 min) wird sie ganz geschlossen und beim Öffnen wiederhergestellt. Kein Hintergrunddienst, kein Always-on |
| Updates | GitHub Actions baut signierte APKs, Renovate hebt GeckoView automatisch an, die App **aktualisiert sich selbst** aus GitHub-Releases (beim Laden im WLAN, ohne Nachfrage, nie während du browst) |

### Bedienung auf der Uhr

- **Bei „Ganz sichtbar“** (Standard): oben im freien Rand Adresse (🔒 = verschlüsselt) und Ladebalken, unten **← Zurück · ••• Menü · ⟳ Neu laden**. Nichts liegt über der Seite.
- **Bei den anderen Rand-Stufen**: unten schwebend **‹ ••• ›** – Zurück, Menü (lange drücken = Zurück), Vor; blendet sich beim Wischen kurz aus.
- **Rand umstellen**: Menü → „Rand“ (Vollbild, Schmal, Mittel, Breit, Ganz sichtbar).
- **Über den Rand schieben** (alle Stufen außer „Ganz sichtbar“): Ist die Seite links, rechts, oben oder unten am Ende, einfach weiterwischen – die ganze Seite wandert mit (bis 20 %), dahinter ist es schwarz. So kommen die vom runden Display abgeschnittenen Ecken in die Mitte. Zurückwischen schiebt sie wieder an ihren Platz; eine neue Seite startet immer unverschoben. Abschaltbar unter *Einstellungen → Bedienung*.
- **Untere Taste**: Zurück in der Seite → bei der ersten Seite zurück zum Zifferblatt (Seite bleibt erhalten).
- **Lünette**: scrollt die Seite; im Menü „Lünette waagerecht“ für breite Seiten.
- **Lange auf einen Link tippen**: Öffnen, als Lesezeichen speichern, Adresse anzeigen.
- **Erweiterungen** (z. B. uBlock Origin, Bitwarden): Das Erweiterungsfenster liegt über der Webseite, ohne sie anzuhalten – so kann z. B. Bitwarden die Felder erkennen und ausfüllen. Sie erscheinen im Menü unter „Erweiterungen“; Tippen öffnet ihr Popup (alternativ *Menü → Erweiterungen → Name → Öffnen*). Unten im Popup: **−** = kleiner (mehr Platz), **✕** = schließen, **+** = größer (wird pro Erweiterung gemerkt).

## Performance

- **Release-Build verwenden**: Debug-Builds (Android Studio „Run“, CI-Artefakt) sind spürbar träger – der Java-Teil läuft dort ohne Optimierung und ohne vorkompilierten Code. Der Release-Build ist mit R8 optimiert und bringt ein **Baseline-Profil** mit (GeckoViews Java-Schicht und die App werden vorab kompiliert, über ProfileInstaller auch bei Installation per ADB).
- Lünette scrollt über Geckos APZ (Compositor-Thread) statt über JavaScript der Seite.
- Keine Meldungen pro Bildschirmbild von Gecko an die App (kein Scroll-/Medien-/Zähler-Delegate), keine Konsolen-Logs.
- Sichtbarer Tab mit hoher Priorität (Inhaltsprozess wird seltener vom System beendet), im Hintergrund normale Priorität.
- **Doppeltipp-Zoom** ist an. Auf Desktop-Seiten wartet Gecko dadurch nach jedem Tipp ~0,3 s auf einen zweiten Tipp – auch beim Tippen in ein Eingabefeld, bevor die Tastatur kommt. Wer es schneller will: *Menü → Doppeltipp-Zoom* aus (Zwei-Finger-Zoom bleibt).
- „Suchen / Adresse“ öffnet die Tastatur sofort.
- Tabs im Hintergrund sind nicht geladen; beim Wechseln wird der Tab aus seinem gespeicherten Zustand (meist aus dem Cache) wiederhergestellt.
- Falls die Lünette auf einer Uhr nicht scrollt: *Einstellungen → Bedienung → Lünette: Kompatibilitätsmodus*.

## Abweichungen vom ursprünglichen Plan

- **Oberfläche ohne Jetpack Compose**: Die Webseite selbst ist ohnehin eine GeckoView (klassische Android-View). Menü, Listen und Einstellungen sind deshalb als schlanke native Views gebaut – das spart Startzeit, Arbeitsspeicher und App-Größe auf der Uhr. Funktional ändert sich nichts.
- **Firefox erscheint inzwischen alle 2 Wochen** (seit Firefox 155, September 2026). Deshalb ist die Update-Kette automatisiert: Renovate → CI → Release → Updater in der App.

## Bauen in Android Studio

1. Aktuelles **Android Studio** installieren (unterstützt Android Gradle Plugin 9.5).
2. *File → Open* → diesen Ordner (`C:\Claude\wearinternet`) öffnen. Gradle synchronisiert und lädt GeckoView (~150 MB) und beim ersten Build uBlock Origin von addons.mozilla.org.
3. Build-Variante wählen (*Build → Select Build Variant*): **githubDebug** zum Ausprobieren.
4. *Build → Build App Bundle(s) / APK(s) → Build APK(s)*. Ergebnis: `app/build/outputs/apk/github/debug/`.

Es entsteht **eine APK pro Prozessor-Architektur** (spart auf der Uhr ca. die Hälfte Speicher). Welche die Uhr braucht:

```
adb shell getprop ro.product.cpu.abilist
```

Steht dort `arm64-v8a` zuerst → `…-arm64-v8a-…apk`, sonst `…-armeabi-v7a-…apk`. Beim Starten direkt aus Android Studio wird automatisch die richtige gewählt.

## Installation per ADB über WLAN

1. Auf der Uhr: *Einstellungen → Info zur Uhr → Software* → 7× auf **Softwareversion** tippen (Entwickleroptionen).
2. *Einstellungen → Entwickleroptionen*: **ADB-Debugging** und **Über WLAN debuggen** einschalten. Uhr und PC müssen im selben WLAN sein.
3. Unter *Über WLAN debuggen → Neues Gerät koppeln* erscheinen IP:Port und ein Kopplungscode. Am PC (Android Studio Terminal):
   ```
   adb pair 192.168.x.y:KOPPEL-PORT      (Code eingeben)
   adb connect 192.168.x.y:PORT          (Port aus "Über WLAN debuggen", nicht der Koppel-Port)
   adb install -r app\build\outputs\apk\github\debug\app-github-arm64-v8a-debug.apk
   ```
4. Alternativ: Uhr erscheint nach dem Koppeln in Android Studio oben als Gerät → ▶ Run.

Debug- und Release-Version haben unterschiedliche Paketnamen und können parallel installiert sein.

### Als Browser für LinkDash / Standardbrowser

Beim ersten Öffnen eines Links fragt Wear OS, welche App verwendet werden soll → **WearInternet** und „Immer“ wählen. Falls eine App Links fest an ein bestimmtes Paket schickt, greift das nicht.

## Release-Signatur (einmalig, wichtig!)

Updates müssen **immer mit demselben Schlüssel** signiert sein – sonst ist eine Neuinstallation nötig (Lesezeichen/Einstellungen gehen verloren). Schlüssel gut sichern (z. B. Passwortmanager + Offline-Kopie).

```
keytool -genkeypair -v -keystore wearinternet-release.jks -alias wearinternet -keyalg RSA -keysize 4096 -validity 10000
```

**Lokal**: `keystore.properties.example` nach `keystore.properties` kopieren und ausfüllen (wird nicht eingecheckt).

**GitHub** (*Repository → Settings → Secrets and variables → Actions → New repository secret*) – dieselben Namen wie in deinen anderen Projekten:

| Secret | Inhalt |
|---|---|
| `ANDROID_KEYSTORE_BASE64` | Keystore als Base64. PowerShell: `[Convert]::ToBase64String([IO.File]::ReadAllBytes("wearinternet-release.jks")) \| Set-Clipboard` |
| `ANDROID_KEYSTORE_PASSWORD` | Keystore-Passwort |
| `ANDROID_KEY_ALIAS` | optional – sonst wird der erste Alias im Keystore verwendet |
| `ANDROID_KEY_PASSWORD` | optional – sonst gleich dem Keystore-Passwort |

Repository-Secrets gelten nur für ihr eigenes Repo – sie müssen in `wearinternet` noch einmal angelegt werden.

## Automatische Updates

1. Repo mit GitHub Desktop veröffentlichen (*Publish repository*; privat ist möglich, dann funktioniert aber der Updater in der App nicht – er braucht öffentliche Releases).
2. **Renovate** aktivieren: <https://github.com/apps/renovate> → für das Repo installieren. Renovate erstellt PRs für neue GeckoView-Versionen; GeckoView-Updates werden nach grünem CI automatisch gemergt.
3. Jeder Merge, der `gradle/libs.versions.toml` ändert, startet den Workflow **Release**: signierte APKs + `update.json` landen als GitHub-Release. Manuell: *Actions → Release → Run workflow* (Versionsnummer eintragen, z. B. `1.1.0`), ein Tag `v1.1.0` pushen oder auf GitHub ein Release von Hand anlegen – der Workflow hängt die Dateien dann an dieses Release an. Ein Release, das schon Dateien hat, wird nie überschrieben.
4. **Automatische Updates** (Variante `github`, Release-Build, ab Android 12):
   - Ein Hintergrund-Job läuft alle ~12 Stunden, **aber nur, wenn die Uhr lädt und im WLAN ist** (wie Google es für Wear OS empfiehlt – der Download ist ~200 MB groß). Zusätzlich schaut die App beim Öffnen 1× täglich nach; findet sie etwas, wird das Update beim nächsten Laden geholt.
   - Er lädt die passende APK aus dem neuesten Release (abgebrochene Downloads werden fortgesetzt), prüft **SHA-256, Paketname, Version und Signatur** und installiert sie **ohne Nachfrage** (`UPDATE_PACKAGES_WITHOUT_USER_ACTION`: die App aktualisiert sich selbst).
   - **Nie während du browst**: Ist die App offen, wird das Update erst eingespielt, wenn du sie verlässt. Die Seite bleibt erhalten; beim nächsten Öffnen erscheint „WearInternet ist jetzt auf Version …“.
   - Lässt Android das stille Update nicht zu, liegt die geprüfte APK bereit und das Menü zeigt **„Update auf …“** (Installation mit Bestätigung). Klappt auch der Installationsdialog auf der Uhr nicht: APK per ADB installieren.
   - Einstellungen → Updates: „Nach Updates suchen“, „Automatisch installieren“ (beides an).
5. **Alternative über Google Play:** interner Testkanal (einmalig 25 $). Dafür die Datei `WearInternet-…-play.aab` aus dem Release hochladen (Variante `play`, ohne eigenen Updater).

## Sicherheit

- Strenger Tracking-Schutz, vollständiger Cookie-Schutz (Cookies pro Website isoliert), Fingerprinting-Schutz, Entfernen von Tracking-Parametern, Global Privacy Control.
- **Nur-HTTPS-Modus** (Standard an); unverschlüsselte Seiten nur nach ausdrücklicher Bestätigung auf der Fehlerseite. Ungültige Zertifikate und Phishing-/Malware-Seiten werden ohne Ausnahme blockiert.
- Webseiten erhalten **keine** Kamera-, Mikrofon-, Standort-, Benachrichtigungs- oder Autoplay-Rechte; die App fordert diese Android-Berechtigungen gar nicht erst an.
- Nur `http`/`https` von außen; externe App-Links (`intent:`, `tel:`, `market:` …), Dateien und interne Ressourcen werden blockiert. Downloads nur nach Rückfrage, gespeichert im Android-Ordner „Download“ (über MediaStore, ohne Speicher-Berechtigung); Firefox-Erweiterungen (.xpi) laufen über den abgesicherten Installationsablauf.
- Erweiterungen laufen in einem eigenen Prozess, nur Mozilla-signierte werden installiert, Berechtigungen werden vorher angezeigt, keine Datenweitergabe an Entwickler.
- Keine nutzerinstallierten CA-Zertifikate, kein `about:config`, kein Remote-Debugging, keine Passwortspeicherung, kein Android-Autofill auf Webseiten, keine externe Gecko-Konfigurationsdatei.
- Optional (Einstellungen → Experimentell): **Website-Isolierung** (Fission, jede Website in eigenem Prozess) und **isolierte Inhaltsprozesse** (Android-Sandbox). Beides ist bei Mozilla für Android noch experimentell und kostet Speicher – deshalb standardmäßig aus.
- Keine Browserdaten in Cloud-Backups oder Geräteübertragungen; Release-Builds mit R8 verkleinert.
- Lieferkette: GeckoView nur aus Mozillas Maven-Repo, Gradle-Distribution per SHA-256 geprüft, Wrapper-Validierung in CI, Actions werden von Renovate auf Commits gepinnt, Updater lädt nur von GitHub-Hosts.

## Bitte auf der Uhr testen

- Installationsdialog des eingebauten Updaters (sonst Rückfallebene ADB).
- „Zu Firefox hinzufügen“ auf addons.mozilla.org (falls nicht: in *Erweiterungen → Per Name oder Link* den Kurznamen aus der Adresse eingeben, z. B. `darkreader`).
- Falls Seiten mit einem der experimentellen Schalter nicht laden: wieder ausschalten, App neu starten.
- Falls einzelne Seiten nicht richtig funktionieren: *Strenger Tracking-Schutz* aus (uBlock Origin blockiert weiter).

## Projektstruktur

```
app/src/main/java/de/wearinternet/browser/
  BrowserActivity.kt        Vollbild-Browser, Menü, Lünette, Swipe-Lock, Akku-Pause, Links von außen
  MainTab.kt                der Browser-Tab (GeckoSession), Sitzung sichern/wiederherstellen, Absturz-Erholung
  Gecko.kt                  GeckoRuntime + Sicherheits-/Darstellungs-Einstellungen
  Delegates.kt              Navigations-Regeln, Berechtigungen, Webseiten-Dialoge
  Downloads.kt              Downloads → Android-Ordner „Download“ (+ DownloadsActivity: Liste)
  KeyboardGate.kt           Option „Tastatur erst beim 2. Tipp“
  TabsActivity.kt           Tabverwaltung
  Extensions.kt             WebExtensions inkl. uBlock Origin, Popups, Berechtigungsabfragen, Updates
  ExtensionPageActivity.kt  Anzeige von Erweiterungs-Popups/-Seiten
  ExtensionsActivity.kt     Erweiterungen verwalten
  SettingsActivity.kt       Einstellungen
  UrlInputActivity.kt       Adresse/Suche (Tastatur, Sprache, Vorschläge)
  EntryListActivity.kt      Lesezeichen & Verlauf
  update/                   eingebauter GitHub-Updater
.github/workflows/          CI (Debug-Build) und Release (signiert, update.json)
renovate.json               automatische Abhängigkeits-Updates
```
