# Changelog

## [1.1.0]

- Bestätigung nach Verbindungsabbruch im Jail: Abfrage mit `ja` bzw. `/jailconfirm`,
  sonst Haftverlängerung, optional SimpleAutoMod-Strafpunkte und Kick nach mehreren Versuchen
- Während der Abfrage läuft die Haftzeit nicht und der Chat ist gesperrt
- Neue Einstellungen unter `confirm` in `config/simplejail.json`

## [1.0.0] – erstes öffentliches Release

- Mehrere benannte Jails/Zellen (`/setjail`, `/deljail`, `/jailtp`, `/jails`)
- Gefängnis-Gelände (`/jailarea`): freie Bewegung im ganzen Gelände, Zellen werden
  automatisch verknüpft
- Haftzeiten (`30m`, `1h30m`, `perm`), laufen nur, solange der Gefangene online ist
- Grund, Admin und Zeitpunkt werden gespeichert (`/jailinfo`)
- Rückkehr an Position, Dimension und Spielmodus vor dem Jail, auch beim
  Offline-Freilassen
- Optionen per `/jails option`: Abenteuermodus, Unverwundbarkeit, PvP-/Item-Sperre,
  Chat-Mute, Actionbar, Ankündigung
- Tab-Vervollständigung für Jails, Zeiten und Gefangene
