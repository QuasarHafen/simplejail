package de.smp.simplejail;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import static de.smp.simplejail.SimpleJail.data;
import static de.smp.simplejail.SimpleJail.msg;

/**
 * Wer im Jail die Verbindung verliert (oder sich ausloggt), muss nach dem naechsten Login
 * mit "ja" bestaetigen. Ohne Bestaetigung wird die Haft verlaengert, optional ein Befehl
 * ausgefuehrt (z. B. SimpleAutoMod-Strafpunkte) und nach mehreren Versuchen gekickt.
 */
final class RejoinConfirm {

    /** UUID -> Tick, bis zu dem bestaetigt werden muss */
    private static final Map<UUID, Long> pending = new HashMap<>();

    private RejoinConfirm() {}

    static boolean isPending(ServerPlayer p) {
        return pending.containsKey(p.getUUID());
    }

    /** Verbindung weg, waehrend er im Jail war. */
    static void onDisconnect(ServerPlayer p) {
        JailData.Prisoner pr = SimpleJail.active(p);
        if (pr == null || !data.confirm.enabled || SimpleJail.stopping) return;
        if (pending.remove(p.getUUID()) != null) {
            // Waehrend der Abfrage ausgeloggt = verweigert
            pr.refusals++;
            extend(pr);
            notifyAdmins(p.level().getServer(), "§f" + pr.name + " §7hat sich waehrend der Jail-Bestaetigung ausgeloggt (Haft verlaengert).");
        }
        pr.needsConfirm = true;
        SimpleJail.saveNow();
    }

    /** Nach dem Login (Gefangener wurde schon ins Jail gebracht). */
    static void onJoin(MinecraftServer server, ServerPlayer p, JailData.Prisoner pr, long tick) {
        if (!data.confirm.enabled || !pr.needsConfirm) return;
        start(p, tick);
    }

    private static void start(ServerPlayer p, long tick) {
        int timeout = Math.max(10, data.confirm.timeoutSec);
        pending.put(p.getUUID(), tick + timeout * 20L);

        MutableComponent yes = Component.literal("§a§l[ JA ]")
            .withStyle(s -> s.withClickEvent(new ClickEvent.RunCommand("/jailconfirm"))
                .withHoverEvent(new HoverEvent.ShowText(Component.literal("§aKlicken zum Bestaetigen"))));
        MutableComponent text = Component.literal(SimpleJail.PREFIX
                + "§cDu hast im Jail die Verbindung verloren.\n"
                + "§7Bestaetige innerhalb von §f" + timeout + " s§7, dass du deine Haft weiter absitzt: ")
            .append(yes)
            .append(Component.literal("\n§7(oder schreibe §fja §7in den Chat). Ohne Bestaetigung wird die Haft verlaengert."));
        p.sendSystemMessage(text);
        p.connection.send(new ClientboundSetTitleTextPacket(Component.literal("§cBestaetigung noetig")));
        p.connection.send(new ClientboundSetSubtitleTextPacket(Component.literal("§7Schreibe §fja §7in den Chat")));
    }

    /** /jailconfirm oder "ja" im Chat. @return true, wenn eine Abfrage offen war. */
    static boolean confirm(ServerPlayer p) {
        if (pending.remove(p.getUUID()) == null) return false;
        JailData.Prisoner pr = SimpleJail.active(p);
        if (pr != null) {
            pr.needsConfirm = false;
            pr.refusals = 0;
            SimpleJail.saveNow();
        }
        p.sendSystemMessage(msg("§aDanke, bestaetigt."));
        return true;
    }

    /** "ja" im Chat abfangen. @return true, wenn die Nachricht geschluckt werden soll. */
    static boolean handleChat(ServerPlayer p, String text) {
        if (!isPending(p)) return false;
        String t = text.trim().toLowerCase(Locale.ROOT);
        if (t.equals("ja") || t.equals("j") || t.equals("yes")) {
            confirm(p);
        } else {
            p.connection.send(new ClientboundSetActionBarTextPacket(Component.literal("§cErst bestaetigen: schreibe §fja")));
        }
        return true; // waehrend der Abfrage geht nichts in den oeffentlichen Chat
    }

    /** Jede Sekunde aufrufen. @return true, wenn fuer diesen Spieler die Actionbar belegt ist. */
    static boolean tick(MinecraftServer server, ServerPlayer p, long tick) {
        Long deadline = pending.get(p.getUUID());
        if (deadline == null) return false;
        long left = (deadline - tick) / 20;
        if (left > 0) {
            p.connection.send(new ClientboundSetActionBarTextPacket(Component.literal(
                "§cJail-Bestaetigung: §fja §cin den Chat schreiben §7– noch §f" + left + " s")));
            return true;
        }
        refuse(server, p, tick);
        return true;
    }

    private static void refuse(MinecraftServer server, ServerPlayer p, long tick) {
        pending.remove(p.getUUID());
        JailData.Prisoner pr = SimpleJail.active(p);
        if (pr == null) return;
        pr.refusals++;
        extend(pr);
        SimpleJail.saveNow();

        String name = p.getName().getString();
        p.sendSystemMessage(msg("§cNicht bestaetigt. Deine Haft wurde verlaengert. §7Restzeit: §f" + Durations.format(pr.remainingSec)));
        notifyAdmins(server, "§f" + name + " §7hat die Jail-Bestaetigung nicht abgegeben (" + pr.refusals + "x).");
        SimpleJail.LOG.info("{} hat die Jail-Bestaetigung verpasst ({}x)", name, pr.refusals);

        String cmd = data.confirm.penaltyCommand;
        if (cmd != null && !cmd.isBlank()) {
            boolean needsAutoMod = cmd.trim().toLowerCase(Locale.ROOT).startsWith("automod");
            if (!needsAutoMod || FabricLoader.getInstance().isModLoaded("simpleautomod")) {
                String filled = cmd.replace("{player}", name).replace("{refusals}", String.valueOf(pr.refusals));
                try {
                    server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), filled);
                } catch (Exception e) {
                    SimpleJail.LOG.error("Strafbefehl '{}' fehlgeschlagen", filled, e);
                }
            }
        }

        int kickAfter = data.confirm.kickAfter;
        if (kickAfter > 0 && pr.refusals >= kickAfter) {
            // needsConfirm bleibt gesetzt -> beim naechsten Login wieder die Abfrage
            p.connection.disconnect(Component.literal("§cDu hast die Jail-Bestaetigung " + pr.refusals
                + "x nicht abgegeben.\n§7Beim naechsten Login bitte mit §fja §7bestaetigen."));
            return;
        }
        if (p.connection != null) start(p, tick); // neue Abfrage
    }

    private static void extend(JailData.Prisoner pr) {
        if (pr.remainingSec >= 0 && data.confirm.penaltySec > 0) pr.remainingSec += data.confirm.penaltySec;
    }

    static void forget(UUID id) {
        pending.remove(id);
    }

    private static void notifyAdmins(MinecraftServer server, String text) {
        Component c = msg(text);
        List<ServerPlayer> admins = new ArrayList<>();
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            try {
                if (Commands.hasPermission(Commands.LEVEL_GAMEMASTERS).test(p.createCommandSourceStack())) admins.add(p);
            } catch (Exception ignored) {}
        }
        admins.forEach(a -> a.sendSystemMessage(c));
    }
}
