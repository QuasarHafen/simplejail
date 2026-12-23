package de.smp.simplejail;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.FabricLoader;

import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/** Gespeicherter Zustand der Mod (config/simplejail.json). */
public class JailData {

    /** Ein Ort in einer bestimmten Dimension. */
    static class Loc {
        String dim;
        double x, y, z;
        float yaw, pitch;
    }

    /** Ein Jail = Ort + erlaubter Bewegungsradius, optional mit Gelaende (Area). */
    static class Jail extends Loc {
        double radius = 1.5;
        String area;                // Name des Gelaendes; null = nur Radius um den Punkt
    }

    /** Quader-Gelaende (z. B. ein ganzes Gefaengnis), definiert durch zwei Eckbloecke. */
    static class Area {
        String dim;
        int x1, y1, z1, x2, y2, z2;
        boolean has1, has2;

        boolean complete() { return has1 && has2 && dim != null; }

        boolean contains(String d, double x, double y, double z) {
            return complete() && dim.equals(d)
                && x >= Math.min(x1, x2) && x < Math.max(x1, x2) + 1
                && y >= Math.min(y1, y2) && y < Math.max(y1, y2) + 1
                && z >= Math.min(z1, z2) && z < Math.max(z1, z2) + 1;
        }

        boolean contains(Loc l) { return l != null && contains(l.dim, l.x, l.y, l.z); }

        String describe() {
            if (!complete()) return "§c(unvollstaendig: " + (has1 ? "" : "pos1 ") + (has2 ? "" : "pos2") + ")";
            return String.format("%s %d %d %d -> %d %d %d", dim,
                Math.min(x1, x2), Math.min(y1, y2), Math.min(z1, z2),
                Math.max(x1, x2), Math.max(y1, y2), Math.max(z1, z2));
        }
    }

    /** Ein Gefangener. */
    static class Prisoner {
        String name;
        String jail;
        String reason;
        String by;
        long since;                 // Zeitpunkt des Einsperrens (Epoch-ms)
        long remainingSec = -1;     // -1 = unbefristet; zaehlt nur, solange der Spieler online ist
        Loc returnTo;               // Wo er vor dem Jail war
        String prevGameMode;        // Spielmodus vor dem Jail
        boolean pendingRelease;     // Wurde freigelassen, waehrend er offline war
        boolean needsConfirm;       // Hat die Verbindung im Jail verloren -> muss beim Login bestaetigen
        int refusals;               // Wie oft die Bestaetigung schon verweigert/verpasst wurde
    }

    /** Bestaetigung nach Verbindungsabbruch im Jail (config/simplejail.json -> "confirm"). */
    static class Confirm {
        boolean enabled = true;
        /** So lange hat der Gefangene nach dem Login Zeit, mit "ja" zu bestaetigen. */
        int timeoutSec = 60;
        /** Pro verpasster Bestaetigung wird die Haft um so viele Sekunden verlaengert (unbefristet bleibt unbefristet). */
        long penaltySec = 1800;
        /**
         * Zusaetzlicher Befehl pro verpasster Bestaetigung, ohne /. Platzhalter: {player} {refusals}.
         * Befehle mit "automod" laufen nur, wenn SimpleAutoMod installiert ist. Leer = aus.
         */
        String penaltyCommand = "automod strike {player} 2 Jail-Bestaetigung verweigert";
        /** Nach so vielen verpassten Bestaetigungen in Folge wird der Spieler gekickt (0 = nie). */
        int kickAfter = 3;
    }

    /** Einstellungen, aenderbar per /jails option <name> <true|false>. */
    static class Settings {
        boolean returnOnRelease = true;   // Nach Freilassung an den alten Ort zurueck
        boolean adventureMode = true;     // Gefangene im Abenteuermodus (kein Abbauen/Bauen)
        boolean invulnerable = true;      // Gefangene nehmen keinen Schaden
        boolean blockPvp = true;          // Gefangene koennen niemanden schlagen
        boolean blockItemUse = true;      // Keine Items benutzen (Enderperlen, Chorusfrucht, Boegen ...)
        boolean muteChat = false;         // Gefangene koennen nicht chatten
        boolean actionBar = true;         // Restzeit in der Actionbar anzeigen
        boolean broadcast = false;        // Jail/Unjail allen Spielern ankuendigen
    }

    Settings settings = new Settings();
    Confirm confirm = new Confirm();
    Map<String, Jail> jails = new TreeMap<>();
    Map<String, Area> areas = new TreeMap<>();
    Map<String, Prisoner> prisoners = new LinkedHashMap<>(); // UUID -> Gefangener

    // ------------------------------------------------------------------ IO

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("simplejail.json");

    static JailData load() {
        if (!Files.exists(FILE)) return new JailData();
        try (Reader r = Files.newBufferedReader(FILE)) {
            JsonElement el = JsonParser.parseReader(r);
            if (el == null || !el.isJsonObject()) return new JailData();
            JsonObject o = el.getAsJsonObject();
            JailData d = (o.has("jailed") && !o.has("prisoners")) ? migrateV1(o) : GSON.fromJson(o, JailData.class);
            if (d.settings == null) d.settings = new Settings();
            if (d.confirm == null) d.confirm = new Confirm();
            if (d.jails == null) d.jails = new TreeMap<>(); else d.jails = new TreeMap<>(d.jails);
            if (d.areas == null) d.areas = new TreeMap<>(); else d.areas = new TreeMap<>(d.areas);
            if (d.prisoners == null) d.prisoners = new LinkedHashMap<>();
            return d;
        } catch (Exception e) {
            SimpleJail.LOG.error("Konnte {} nicht lesen – starte mit leerem Zustand", FILE, e);
            return new JailData();
        }
    }

    static void save(JailData d) {
        try {
            Files.createDirectories(FILE.getParent());
            Path tmp = FILE.resolveSibling("simplejail.json.tmp");
            try (Writer w = Files.newBufferedWriter(tmp)) { GSON.toJson(d, w); }
            Files.move(tmp, FILE, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            SimpleJail.LOG.error("Konnte {} nicht speichern", FILE, e);
        }
    }

    /** Uebernimmt die Daten aus Version 1 (ein Jail-Punkt + Liste von UUIDs). */
    private static JailData migrateV1(JsonObject o) {
        JailData d = new JailData();
        if (o.has("dimension")) {
            Jail j = new Jail();
            j.dim = o.get("dimension").getAsString();
            j.x = o.get("x").getAsDouble();
            j.y = o.get("y").getAsDouble();
            j.z = o.get("z").getAsDouble();
            j.yaw = o.has("yaw") ? o.get("yaw").getAsFloat() : 0;
            j.pitch = o.has("pitch") ? o.get("pitch").getAsFloat() : 0;
            if (o.has("radius")) j.radius = o.get("radius").getAsDouble();
            d.jails.put("default", j);
        }
        for (Map.Entry<String, JsonElement> e : o.getAsJsonObject("jailed").entrySet()) {
            Prisoner p = new Prisoner();
            p.name = e.getValue().getAsString();
            p.jail = "default";
            p.reason = "Kein Grund angegeben";
            p.by = "?";
            p.since = System.currentTimeMillis();
            d.prisoners.put(e.getKey(), p);
        }
        SimpleJail.LOG.info("SimpleJail: Daten aus Version 1 uebernommen ({} Gefangene)", d.prisoners.size());
        return d;
    }
}
