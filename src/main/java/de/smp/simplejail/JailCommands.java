package de.smp.simplejail;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.server.level.ServerPlayer;

import java.lang.reflect.Field;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static de.smp.simplejail.SimpleJail.data;
import static de.smp.simplejail.SimpleJail.msg;

/**
 * /jail <spieler> [jail] [dauer] [grund ...]   einsperren (alles nach dem Spieler ist optional)
 * /unjail <spieler>                            freilassen (auch offline)
 * /jailinfo <spieler>                          Details zu einem Gefangenen
 * /setjail <name> [radius]                     Jail an eigener Position anlegen / verschieben
 * /jailarea <name> pos1|pos2|delete           Gefaengnis-Gelaende (Quader) festlegen
 * /deljail <name>                              Jail loeschen
 * /jailtp <name>                               selbst zum Jail teleportieren
 * /jails                                       Uebersicht ueber Jails und Gefangene
 * /jails option [name] [true|false]            Einstellungen anzeigen / aendern
 * /jails reload                                config/simplejail.json neu laden
 * /jailconfirm                                 Gefangener bestaetigt nach Verbindungsabbruch (alle Spieler)
 */
final class JailCommands {

    private static final DateTimeFormatter DATE =
        DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(ZoneId.systemDefault());

    private static final List<String> OPTIONS =
        Arrays.stream(JailData.Settings.class.getDeclaredFields()).map(Field::getName).toList();

    private static final SuggestionProvider<CommandSourceStack> JAILS =
        (c, b) -> SharedSuggestionProvider.suggest(data.jails.keySet(), b);
    private static final SuggestionProvider<CommandSourceStack> AREAS =
        (c, b) -> SharedSuggestionProvider.suggest(data.areas.keySet(), b);
    private static final SuggestionProvider<CommandSourceStack> PRISONERS =
        (c, b) -> SharedSuggestionProvider.suggest(
            data.prisoners.values().stream().filter(p -> !p.pendingRelease).map(p -> p.name).toList(), b);

    private JailCommands() {}

    static void register(CommandDispatcher<CommandSourceStack> d) {
        // Fuer Gefangene: Bestaetigung nach Verbindungsabbruch (kein OP noetig)
        d.register(Commands.literal("jailconfirm")
            .executes(c -> {
                ServerPlayer p = c.getSource().getPlayerOrException();
                if (!RejoinConfirm.confirm(p)) {
                    c.getSource().sendFailure(msg("§7Es gibt gerade nichts zu bestaetigen."));
                    return 0;
                }
                return 1;
            }));

        d.register(Commands.literal("jail")
            .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
            .then(Commands.argument("spieler", EntityArgument.player())
                .executes(c -> jail(c, ""))
                .then(Commands.argument("optionen", StringArgumentType.greedyString())
                    .suggests(JailCommands::suggestJailOptions)
                    .executes(c -> jail(c, StringArgumentType.getString(c, "optionen"))))));

        d.register(Commands.literal("unjail")
            .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
            .then(Commands.argument("spieler", StringArgumentType.word()).suggests(PRISONERS)
                .executes(JailCommands::unjail)));

        d.register(Commands.literal("jailinfo")
            .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
            .then(Commands.argument("spieler", StringArgumentType.word()).suggests(PRISONERS)
                .executes(JailCommands::info)));

        d.register(Commands.literal("setjail")
            .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
            .then(Commands.argument("name", StringArgumentType.word()).suggests(JAILS)
                .executes(c -> setJail(c, -1))
                .then(Commands.argument("radius", DoubleArgumentType.doubleArg(0.5, 64))
                    .executes(c -> setJail(c, DoubleArgumentType.getDouble(c, "radius"))))));

        d.register(Commands.literal("jailarea")
            .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
            .then(Commands.argument("name", StringArgumentType.word()).suggests(AREAS)
                .then(Commands.literal("pos1").executes(c -> setCorner(c, true)))
                .then(Commands.literal("pos2").executes(c -> setCorner(c, false)))
                .then(Commands.literal("delete").executes(JailCommands::delArea))));

        d.register(Commands.literal("deljail")
            .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
            .then(Commands.argument("name", StringArgumentType.word()).suggests(JAILS)
                .executes(JailCommands::delJail)));

        d.register(Commands.literal("jailtp")
            .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
            .then(Commands.argument("name", StringArgumentType.word()).suggests(JAILS)
                .executes(JailCommands::jailTp)));

        d.register(Commands.literal("jails")
            .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
            .executes(JailCommands::overview)
            .then(Commands.literal("reload").executes(JailCommands::reload))
            .then(Commands.literal("option")
                .executes(JailCommands::showOptions)
                .then(Commands.argument("name", StringArgumentType.word())
                    .suggests((c, b) -> SharedSuggestionProvider.suggest(OPTIONS, b))
                    .then(Commands.argument("wert", BoolArgumentType.bool())
                        .executes(JailCommands::setOption)))));
    }

    // ================================================================ /jail

    private static int jail(CommandContext<CommandSourceStack> c, String opts) throws CommandSyntaxException {
        CommandSourceStack src = c.getSource();
        ServerPlayer target = EntityArgument.getPlayer(c, "spieler");

        List<String> t = new ArrayList<>(Arrays.asList(opts.trim().split("\\s+")));
        t.removeIf(String::isEmpty);
        int i = 0;

        String jail = null;
        if (i < t.size() && data.jails.containsKey(t.get(i))) jail = t.get(i++);

        long seconds = -1;
        if (i < t.size() && Durations.isDuration(t.get(i))) seconds = Durations.parse(t.get(i++));

        String reason = i < t.size() ? String.join(" ", t.subList(i, t.size())) : "Kein Grund angegeben";

        if (jail == null) {
            if (data.jails.isEmpty()) {
                src.sendFailure(msg("§cEs gibt noch kein Jail. Lege eins mit §f/setjail <name>§c an."));
                return 0;
            }
            if (data.jails.size() == 1) jail = data.jails.keySet().iterator().next();
            else if (data.jails.containsKey("default")) jail = "default";
            else {
                src.sendFailure(msg("§cWelches Jail? Verfuegbar: §f" + String.join(", ", data.jails.keySet())));
                return 0;
            }
        }

        boolean update = SimpleJail.jail(src.getServer(), target, jail, seconds, reason, src.getTextName());
        String name = target.getName().getString();
        String text = (update ? "§eHaft von §f" + name + "§e aktualisiert: " : "§f" + name + "§a eingesperrt: ")
            + "§7Jail §f" + jail + "§7, Dauer §f" + Durations.format(seconds) + "§7, Grund: §f" + reason;
        src.sendSuccess(() -> msg(text), true);
        return 1;
    }

    /** Tab-Vervollstaendigung fuer "[jail] [dauer] [grund]". */
    private static CompletableFuture<Suggestions> suggestJailOptions(CommandContext<CommandSourceStack> c, SuggestionsBuilder b) {
        String rem = b.getRemaining();
        int lastSpace = rem.lastIndexOf(' ');
        String done = rem.substring(0, lastSpace + 1).trim();
        String[] parts = done.isEmpty() ? new String[0] : done.split("\\s+");
        SuggestionsBuilder sb = b.createOffset(b.getStart() + lastSpace + 1);

        List<String> s = new ArrayList<>();
        if (parts.length == 0) {
            s.addAll(data.jails.keySet());
            s.addAll(Durations.SUGGESTIONS);
        } else if (parts.length == 1 && data.jails.containsKey(parts[0])) {
            s.addAll(Durations.SUGGESTIONS);
        }
        return SharedSuggestionProvider.suggest(s, sb);
    }

    // ================================================================ /unjail, /jailinfo

    private static int unjail(CommandContext<CommandSourceStack> c) {
        String name = StringArgumentType.getString(c, "spieler");
        String key = SimpleJail.findPrisoner(name);
        if (key == null) {
            c.getSource().sendFailure(msg("§c" + name + " ist nicht im Jail."));
            return 0;
        }
        boolean online = c.getSource().getServer().getPlayerList().getPlayer(UUID.fromString(key)) != null;
        String realName = data.prisoners.get(key).name;
        SimpleJail.release(c.getSource().getServer(), key, c.getSource().getTextName());
        c.getSource().sendSuccess(() -> msg("§f" + realName + "§a wurde freigelassen"
            + (online ? "." : " §7(wird beim naechsten Login zurueckgebracht).")), true);
        return 1;
    }

    private static int info(CommandContext<CommandSourceStack> c) {
        String name = StringArgumentType.getString(c, "spieler");
        String key = SimpleJail.findPrisoner(name);
        if (key == null) {
            c.getSource().sendFailure(msg("§c" + name + " ist nicht im Jail."));
            return 0;
        }
        JailData.Prisoner p = data.prisoners.get(key);
        String back = p.returnTo == null ? "unbekannt"
            : String.format("%s %.0f %.0f %.0f", p.returnTo.dim, p.returnTo.x, p.returnTo.y, p.returnTo.z);
        String text = "§6" + p.name + "\n"
            + " §7Jail: §f" + p.jail + "\n"
            + " §7Restzeit: §f" + Durations.format(p.remainingSec) + " §8(zaehlt nur online)\n"
            + " §7Grund: §f" + p.reason + "\n"
            + " §7Von: §f" + p.by + " §7am §f" + DATE.format(Instant.ofEpochMilli(p.since)) + "\n"
            + " §7Zurueck nach: §f" + back;
        c.getSource().sendSuccess(() -> msg(text), false);
        return 1;
    }

    // ================================================================ Jails verwalten

    private static int setJail(CommandContext<CommandSourceStack> c, double radius) throws CommandSyntaxException {
        ServerPlayer admin = c.getSource().getPlayerOrException();
        String name = StringArgumentType.getString(c, "name");
        JailData.Jail j = data.jails.get(name);
        boolean existed = j != null;
        if (j == null) j = new JailData.Jail();
        SimpleJail.fill(j, admin);
        if (radius > 0) j.radius = radius;
        j.area = SimpleJail.areaContaining(j);   // liegt die Zelle in einem Gelaende? -> automatisch verknuepfen
        data.jails.put(name, j);
        SimpleJail.saveNow();
        JailData.Jail fj = j;
        String mode = fj.area != null ? "§7, Gelaende §f" + fj.area : String.format("§7, Radius %.1f", fj.radius);
        c.getSource().sendSuccess(() -> msg("§aJail §f" + name + "§a " + (existed ? "verschoben" : "angelegt")
            + String.format(" §7(%s %.1f %.1f %.1f", fj.dim, fj.x, fj.y, fj.z) + mode + "§7)"), true);
        return 1;
    }

    private static int setCorner(CommandContext<CommandSourceStack> c, boolean first) throws CommandSyntaxException {
        ServerPlayer admin = c.getSource().getPlayerOrException();
        String name = StringArgumentType.getString(c, "name");
        String dim = SimpleJail.dimId((net.minecraft.server.level.ServerLevel) admin.level());
        JailData.Area a = data.areas.computeIfAbsent(name, k -> new JailData.Area());
        if (a.dim != null && !a.dim.equals(dim)) { a.has1 = false; a.has2 = false; } // andere Dimension -> neu anfangen
        a.dim = dim;
        int x = admin.blockPosition().getX(), y = admin.blockPosition().getY(), z = admin.blockPosition().getZ();
        if (first) { a.x1 = x; a.y1 = y; a.z1 = z; a.has1 = true; }
        else       { a.x2 = x; a.y2 = y; a.z2 = z; a.has2 = true; }

        // Alle Jails, die im fertigen Gelaende liegen, automatisch verknuepfen
        List<String> linked = new ArrayList<>();
        for (Map.Entry<String, JailData.Jail> e : data.jails.entrySet()) {
            JailData.Jail j = e.getValue();
            if (a.contains(j)) { j.area = name; linked.add(e.getKey()); }
            else if (name.equals(j.area)) j.area = null;
        }
        SimpleJail.saveNow();
        String text = "§aGelaende §f" + name + "§a " + (first ? "pos1" : "pos2") + String.format(" = %d %d %d", x, y, z)
            + "\n §7" + a.describe()
            + (a.complete() ? "\n §7Verknuepfte Jails: §f" + (linked.isEmpty() ? "keine" : String.join(", ", linked)) : "");
        c.getSource().sendSuccess(() -> msg(text), true);
        return 1;
    }

    private static int delArea(CommandContext<CommandSourceStack> c) {
        String name = StringArgumentType.getString(c, "name");
        if (data.areas.remove(name) == null) {
            c.getSource().sendFailure(msg("§cGelaende §f" + name + "§c gibt es nicht."));
            return 0;
        }
        data.jails.values().forEach(j -> { if (name.equals(j.area)) j.area = null; });
        SimpleJail.saveNow();
        c.getSource().sendSuccess(() -> msg("§aGelaende §f" + name + "§a geloescht. Betroffene Jails nutzen wieder ihren Radius."), true);
        return 1;
    }

    private static int delJail(CommandContext<CommandSourceStack> c) {
        String name = StringArgumentType.getString(c, "name");
        if (!data.jails.containsKey(name)) {
            c.getSource().sendFailure(msg("§cJail §f" + name + "§c gibt es nicht."));
            return 0;
        }
        long inside = data.prisoners.values().stream().filter(p -> !p.pendingRelease && name.equals(p.jail)).count();
        if (inside > 0) {
            c.getSource().sendFailure(msg("§cIn §f" + name + "§c sitzen noch " + inside
                + " Gefangene. Erst freilassen oder in ein anderes Jail stecken."));
            return 0;
        }
        data.jails.remove(name);
        SimpleJail.saveNow();
        c.getSource().sendSuccess(() -> msg("§aJail §f" + name + "§a geloescht."), true);
        return 1;
    }

    private static int jailTp(CommandContext<CommandSourceStack> c) throws CommandSyntaxException {
        ServerPlayer admin = c.getSource().getPlayerOrException();
        String name = StringArgumentType.getString(c, "name");
        JailData.Jail j = data.jails.get(name);
        if (j == null) {
            c.getSource().sendFailure(msg("§cJail §f" + name + "§c gibt es nicht."));
            return 0;
        }
        SimpleJail.teleport(c.getSource().getServer(), admin, j);
        return 1;
    }

    private static int overview(CommandContext<CommandSourceStack> c) {
        StringBuilder b = new StringBuilder("§6Jails:");
        if (data.jails.isEmpty()) b.append(" §7keine – /setjail <name>");
        for (Map.Entry<String, JailData.Jail> e : data.jails.entrySet()) {
            JailData.Jail j = e.getValue();
            long n = data.prisoners.values().stream().filter(p -> !p.pendingRelease && e.getKey().equals(p.jail)).count();
            String mode = j.area != null ? "Gelaende " + j.area : String.format("r=%.1f", j.radius);
            b.append(String.format("\n §f%s §7%s %.0f %.0f %.0f, %s §8(%d drin)", e.getKey(), j.dim, j.x, j.y, j.z, mode, n));
        }
        if (!data.areas.isEmpty()) {
            b.append("\n§6Gelaende:");
            data.areas.forEach((k, a) -> b.append("\n §f").append(k).append(" §7").append(a.describe()));
        }
        b.append("\n§6Gefangene:");
        boolean any = false;
        for (Map.Entry<String, JailData.Prisoner> e : data.prisoners.entrySet()) {
            JailData.Prisoner p = e.getValue();
            if (p.pendingRelease) continue;
            any = true;
            boolean online = c.getSource().getServer().getPlayerList().getPlayer(UUID.fromString(e.getKey())) != null;
            b.append("\n ").append(online ? "§a● " : "§7○ ").append("§f").append(p.name)
                .append(" §7in §f").append(p.jail)
                .append(" §7– ").append(Durations.format(p.remainingSec))
                .append(" §7– ").append(p.reason);
            if (!data.jails.containsKey(p.jail)) b.append(" §c(Jail fehlt!)");
        }
        if (!any) b.append(" §7niemand");
        String text = b.toString();
        c.getSource().sendSuccess(() -> msg(text), false);
        return 1;
    }

    private static int reload(CommandContext<CommandSourceStack> c) {
        SimpleJail.data = JailData.load();
        c.getSource().sendSuccess(() -> msg("§aKonfiguration neu geladen."), true);
        return 1;
    }

    // ================================================================ Optionen

    private static int showOptions(CommandContext<CommandSourceStack> c) {
        StringBuilder b = new StringBuilder("§6Optionen §7(/jails option <name> <true|false>):");
        for (String o : OPTIONS) {
            try {
                Field f = JailData.Settings.class.getDeclaredField(o);
                f.setAccessible(true);
                boolean v = f.getBoolean(data.settings);
                b.append("\n ").append(v ? "§a✔ " : "§c✘ ").append("§f").append(o);
            } catch (ReflectiveOperationException ignored) {}
        }
        String text = b.toString();
        c.getSource().sendSuccess(() -> msg(text), false);
        return 1;
    }

    private static int setOption(CommandContext<CommandSourceStack> c) {
        String name = StringArgumentType.getString(c, "name");
        boolean value = BoolArgumentType.getBool(c, "wert");
        if (!OPTIONS.contains(name)) {
            c.getSource().sendFailure(msg("§cUnbekannte Option. Moeglich: §f" + String.join(", ", OPTIONS)));
            return 0;
        }
        try {
            Field f = JailData.Settings.class.getDeclaredField(name);
            f.setAccessible(true);
            f.setBoolean(data.settings, value);
        } catch (ReflectiveOperationException e) {
            c.getSource().sendFailure(msg("§cFehler: " + e.getMessage()));
            return 0;
        }
        SimpleJail.saveNow();
        c.getSource().sendSuccess(() -> msg("§aOption §f" + name + "§a = §f" + value), true);
        return 1;
    }
}
