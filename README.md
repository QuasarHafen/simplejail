# SimpleJail

[![Modrinth](https://img.shields.io/badge/Modrinth-SimpleJail-00AF5C?logo=modrinth)](https://modrinth.com/mod/simplejail)
[![CurseForge](https://img.shields.io/badge/CurseForge-SimpleJail-F16436?logo=curseforge)](https://www.curseforge.com/minecraft/mc-mods/simplejail)
[![GitHub Release](https://img.shields.io/github/v/release/QuasarHafen/simplejail)](https://github.com/QuasarHafen/simplejail/releases)
![Minecraft](https://img.shields.io/badge/Minecraft-26.3-62B47A)
![Loader](https://img.shields.io/badge/Loader-Fabric-DBD0B4)
![Side](https://img.shields.io/badge/Side-Server-blue)

Eine schlanke, **rein serverseitige** Jail-Mod für Fabric. Admins sperren Spieler in
Zellen oder auf ein ganzes Gefängnis-Gelände, mit Haftzeit, Grund und automatischer
Rückkehr an den alten Ort. Spieler brauchen **keine** Mod auf dem Client.

> [!NOTE]
> **Downloads gibt es auch auf [Modrinth](https://modrinth.com/mod/simplejail) und
> [CurseForge](https://www.curseforge.com/minecraft/mc-mods/simplejail).**
> Alle drei Seiten bekommen bei jedem Release dieselbe Jar. Wer Updates automatisch
> über einen Launcher oder AutoModpack bezieht, nimmt am besten Modrinth.

---

## Funktionen

- **Mehrere Jails/Zellen**, jeweils mit eigenem Bewegungsradius
- **Gefängnis-Gelände:** Gefangene bewegen sich frei im ganzen Gelände (Hof, Kantine …),
  die Grenze wirkt wie eine unsichtbare Wand
- **Haftzeit** (`30m`, `1h30m`, `2d`, `perm`), läuft nur, solange der Gefangene online ist.
  Bei Ablauf wird er automatisch freigelassen
- **Grund** und Admin werden gespeichert (`/jailinfo`)
- **Rückkehr:** Position, Dimension und Spielmodus werden gemerkt und beim Freilassen
  wiederhergestellt, auch wenn der Spieler gerade offline ist
- **Ausbruchsicher:** Wer sich zu weit entfernt oder in einer anderen Dimension landet,
  wird sofort zurückgeholt. Tod, `/home`, Portale, Enderperlen, Chorusfrucht, Elytra und
  Ausloggen bringen also nichts
- Optional: Abenteuermodus, Unverwundbarkeit, PvP- und Item-Sperre, Chat-Mute,
  Ankündigung an alle
- **Bestätigung nach Verbindungsabbruch:** Wer im Jail rausfliegt oder sich ausloggt, muss
  nach dem Login mit `ja` bestätigen. Sonst wird die Haft verlängert, optional gibt es
  SimpleAutoMod-Strafpunkte, und nach mehreren Versuchen wird gekickt
- Restzeit in der Actionbar, Tab-Vervollständigung für alle Befehle
- Daten überleben Neustarts (`config/simplejail.json`)

## Installation

1. Jar herunterladen (Modrinth, CurseForge oder [GitHub Releases](https://github.com/QuasarHafen/simplejail/releases))
2. In den `mods`-Ordner des **Servers** legen
3. Voraussetzung: [Fabric API](https://modrinth.com/mod/fabric-api)

| | |
|---|---|
| Minecraft | 26.3 |
| Loader | Fabric Loader ≥ 0.20.1 |
| Abhängigkeit | Fabric API |
| Java | 25 |
| Client | nicht nötig |

## Befehle

Alle Befehle brauchen OP-Level 2.

| Befehl | Wirkung |
|---|---|
| `/setjail <name> [radius]` | Jail/Zelle an deiner Position anlegen oder verschieben |
| `/jailarea <name> pos1\|pos2` | Gefängnis-Gelände (Quader) an deiner Position aufspannen |
| `/jailarea <name> delete` | Gelände löschen |
| `/jail <spieler> [jail] [dauer] [grund]` | Einsperren, alles nach dem Spieler ist optional |
| `/unjail <spieler>` | Freilassen, zurück an den alten Ort (auch offline) |
| `/jailinfo <spieler>` | Jail, Restzeit, Grund, wer/wann, Rückkehrort |
| `/jails` | Übersicht über alle Jails, Gelände und Gefangenen (● = online) |
| `/jailtp <name>` | Selbst zum Jail teleportieren |
| `/deljail <name>` | Jail löschen (nur wenn leer) |
| `/jails option [name] [true\|false]` | Einstellungen anzeigen/ändern |
| `/jails reload` | `config/simplejail.json` neu laden |
| `/jailconfirm` | Gefangener bestätigt nach Verbindungsabbruch (ohne OP) |

**Zeitangaben:** `s m h d w`, kombinierbar (`1h30m`), `perm` = unbefristet.

### Beispiele

```
/setjail knast
/jail Tim                         unbefristet, Standard-Jail
/jail Tim 30m Griefing            Jail-Name weglassbar, wenn es nur eins gibt
/jail Tim knast 1d2h Spawn zerstört
/jail Tim knast perm              erneutes /jail ändert nur die Haft, der alte Ort bleibt gespeichert
/unjail Tim
```

### Gefängnis mit Zellen

```
/jailarea knast pos1     an eine untere Ecke des Geländes stellen (Fundament)
/jailarea knast pos2     an die gegenüberliegende obere Ecke (Dachhöhe)
/setjail zelle1          in Zelle 1 stellen, wird automatisch mit "knast" verknüpft
/setjail zelle2
/jail Tim zelle1 2h Griefing
```

Tim startet in Zelle 1 und darf sich im ganzen Gelände bewegen. Wer die Grenze
überschreitet, wird auf seine letzte gültige Position zurückgesetzt. Das Gelände ist ein
Quader und begrenzt auch die Höhe, setz `pos2` also mindestens auf Dachhöhe.
Zellen außerhalb eines Geländes nutzen weiter ihren Radius.

## Optionen

Umschalten per `/jails option <name> <true|false>`.

| Option | Standard | Bedeutung |
|---|:---:|---|
| `returnOnRelease` | ✔ | nach Freilassung an den alten Ort |
| `adventureMode` | ✔ | kein Abbauen/Bauen im Jail |
| `invulnerable` | ✔ | Gefangene nehmen keinen Schaden |
| `blockPvp` | ✔ | Gefangene können niemanden schlagen |
| `blockItemUse` | ✔ | keine Items benutzen (Perlen, Chorus, Bögen, Essen) |
| `muteChat` | ✘ | Gefangene können nicht chatten |
| `actionBar` | ✔ | Restzeit anzeigen |
| `broadcast` | ✘ | Jail/Unjail allen ankündigen |

## Bestätigung nach Verbindungsabbruch

Verliert ein Gefangener die Verbindung (oder loggt sich aus), bekommt er beim nächsten Login
eine Abfrage mit klickbarem **[ JA ]**. Er kann auch einfach `ja` in den Chat schreiben oder
`/jailconfirm` eingeben. Solange die Abfrage offen ist, läuft seine Haftzeit nicht weiter und
er kann nicht chatten. Server-Neustarts zählen nicht.

Ohne Bestätigung innerhalb der Frist:
1. Die Haft wird verlängert (unbefristet bleibt unbefristet)
2. Der Strafbefehl läuft (Standard: 2 Strafpunkte in SimpleAutoMod, nur wenn installiert)
3. Admins bekommen eine Meldung, danach startet eine neue Abfrage
4. Nach `kickAfter` verpassten Abfragen wird er gekickt, beim nächsten Login geht es weiter

Einstellbar in `config/simplejail.json` unter `confirm`, danach `/jails reload`:

| Feld | Standard | Bedeutung |
|---|---|---|
| `enabled` | `true` | Abfrage an/aus |
| `timeoutSec` | `60` | Zeit zum Bestätigen |
| `penaltySec` | `1800` | Verlängerung pro verpasster Abfrage |
| `penaltyCommand` | `automod strike {player} 2 Jail-Bestaetigung verweigert` | Befehl ohne `/`, leer = aus |
| `kickAfter` | `3` | Kick nach so vielen verpassten Abfragen, `0` = nie |

## Aus dem Quellcode bauen

```bash
git clone https://github.com/QuasarHafen/simplejail.git
cd simplejail
gradle build          # oder in VS Code: Gradle-Seitenleiste → Tasks → build → build
```

Die Jar liegt danach in `build/libs/`. Benötigt JDK 25.

## Hinweise

- Die Meldungen im Spiel sind derzeit **nur auf Deutsch**.
- Fehler und Wünsche bitte als [Issue](https://github.com/QuasarHafen/simplejail/issues) melden.

---

### English

SimpleJail is a lightweight, **server-side only** jail mod for Fabric 26.3: multiple
cells, whole prison areas with an invisible border, jail durations, reasons, and
automatic return to the previous location. No client mod required. In-game messages are
currently German only. Available on **[Modrinth](https://modrinth.com/mod/simplejail)**,
**[CurseForge](https://www.curseforge.com/minecraft/mc-mods/simplejail)** and
[GitHub Releases](https://github.com/QuasarHafen/simplejail/releases).

## Lizenz

[MIT](LICENSE)
