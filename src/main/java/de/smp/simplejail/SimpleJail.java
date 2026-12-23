package de.smp.simplejail;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * SimpleJail 2 – serverseitige Jail-Mod fuer Fabric.
 * Befehle siehe {@link JailCommands}, Daten siehe {@link JailData}.
 */
public class SimpleJail implements ModInitializer {

    static final Logger LOG = LoggerFactory.getLogger("SimpleJail");
    static final String PREFIX = "§8[§cJail§8] §r";

    static JailData data = new JailData();
    static boolean dirty;
    /** Server faehrt herunter: Verbindungsabbrueche zaehlen dann nicht fuer die Jail-Bestaetigung. */
    static boolean stopping;
    private static long ticks;
    /** Letzte gueltige Position im Gelaende (nur im Speicher). */
    private static final Map<UUID, JailData.Loc> lastInside = new HashMap<>();

    @Override
    public void onInitialize() {
        data = JailData.load();

        CommandRegistrationCallback.EVENT.register((dispatcher, registry, env) -> JailCommands.register(dispatcher));
        ServerTickEvents.END_SERVER_TICK.register(SimpleJail::tick);
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> onJoin(server, handler.getPlayer()));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            RejoinConfirm.onDisconnect(handler.getPlayer());
            RejoinConfirm.forget(handler.getPlayer().getUUID());
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> { stopping = true; JailData.save(data); });

        // Schutz / Einschraenkungen fuer Gefangene
        ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) ->
            !(data.settings.invulnerable && entity instanceof ServerPlayer p && isJailed(p)));
        AttackEntityCallback.EVENT.register((player, world, hand, entity, hit) ->
            data.settings.blockPvp && isJailed(player) ? InteractionResult.FAIL : InteractionResult.PASS);
        UseItemCallback.EVENT.register((player, world, hand) ->
            data.settings.blockItemUse && isJailed(player) ? InteractionResult.FAIL : InteractionResult.PASS);
        ServerMessageEvents.ALLOW_CHAT_MESSAGE.register((message, sender, params) -> {
            if (RejoinConfirm.handleChat(sender, message.signedContent())) return false;
            if (data.settings.muteChat && isJailed(sender)) {
                sender.connection.send(new ClientboundSetActionBarTextPacket(msg("§cIm Jail kannst du nicht chatten.")));
                return false;
            }
            return true;
        });
    }

    // ================================================================ Kernlogik

    /** Sperrt einen (online) Spieler ein oder aktualisiert eine bestehende Haft. */
    static boolean jail(MinecraftServer server, ServerPlayer target, String jailName, long seconds, String reason, String by) {
        JailData.Jail jail = data.jails.get(jailName);
        String key = target.getUUID().toString();
        JailData.Prisoner pr = data.prisoners.get(key);
        boolean update = pr != null && !pr.pendingRelease;

        if (!update) {
            pr = new JailData.Prisoner();
            pr.returnTo = locOf(target);                         // alter Ort merken
            pr.prevGameMode = target.gameMode.getGameModeForPlayer().name();
            pr.since = System.currentTimeMillis();
        }
        pr.name = target.getName().getString();
        pr.jail = jailName;
        pr.remainingSec = seconds;
        pr.reason = reason;
        pr.by = by;
        pr.pendingRelease = false;
        data.prisoners.put(key, pr);
        saveNow();

        enforce(server, target, jail);
        target.connection.send(new ClientboundSetActionBarTextPacket(msg("§cDu wurdest ins Jail gesteckt. §7Dauer: §f" + Durations.format(seconds)
            + " §7– Grund: §f" + reason)));
        if (data.settings.broadcast) {
            server.getPlayerList().broadcastSystemMessage(msg("§f" + pr.name + " §7wurde eingesperrt. Grund: §f" + reason), false);
        }
        LOG.info("{} -> Jail '{}' ({}), Grund: {}, von {}", pr.name, jailName, Durations.format(seconds), reason, by);
        return update;
    }

    /** Laesst frei. Ist der Spieler offline, passiert das beim naechsten Einloggen. */
    static void release(MinecraftServer server, String key, String by) {
        JailData.Prisoner pr = data.prisoners.get(key);
        if (pr == null) return;
        ServerPlayer p = server.getPlayerList().getPlayer(UUID.fromString(key));
        if (p == null) {
            pr.pendingRelease = true;
        } else {
            finishRelease(server, p, pr);
            data.prisoners.remove(key);
        }
        saveNow();
        if (data.settings.broadcast) {
            server.getPlayerList().broadcastSystemMessage(msg("§f" + pr.name + " §7ist wieder frei."), false);
        }
        LOG.info("{} freigelassen von {}", pr.name, by);
    }

    private static void finishRelease(MinecraftServer server, ServerPlayer p, JailData.Prisoner pr) {
        RejoinConfirm.forget(p.getUUID());
        lastInside.remove(p.getUUID());
        if (pr.prevGameMode != null) {
            try { p.setGameMode(GameType.valueOf(pr.prevGameMode)); } catch (IllegalArgumentException ignored) {}
        }
        if (data.settings.returnOnRelease && pr.returnTo != null && teleport(server, p, pr.returnTo)) {
            p.connection.send(new ClientboundSetActionBarTextPacket(msg("§aDu bist frei und wurdest an deinen alten Ort zurueckgebracht.")));
        } else {
            p.connection.send(new ClientboundSetActionBarTextPacket(msg("§aDu bist frei.")));
        }
    }

    // ================================================================ Events

    private static void tick(MinecraftServer server) {
        ticks++;
        if (!data.prisoners.isEmpty()) {
            boolean fullSecond = ticks % 20 == 0;
            List<String> expired = new ArrayList<>();

            // Kopie: ein Kick (z. B. durch die Jail-Bestaetigung) veraendert sonst die Liste waehrend der Schleife
            for (ServerPlayer p : new ArrayList<>(server.getPlayerList().getPlayers())) {
                JailData.Prisoner pr = active(p);
                if (pr == null) continue;
                JailData.Jail jail = data.jails.get(pr.jail);
                if (jail == null) continue;

                // Der eigentliche Loop
                String dim = dimId((ServerLevel) p.level());
                JailData.Area area = jail.area == null ? null : data.areas.get(jail.area);
                if (area != null && area.complete()) {
                    // Gelaende-Modus: frei bewegen, an der Grenze wie gegen eine Wand
                    if (area.contains(dim, p.getX(), p.getY(), p.getZ())) {
                        lastInside.put(p.getUUID(), locOf(p));
                    } else {
                        JailData.Loc back = lastInside.get(p.getUUID());
                        teleport(server, p, area.contains(back) ? back : jail);
                    }
                } else {
                    // Radius-Modus: zu weit weg oder falsche Dimension -> zurueck
                    double dx = p.getX() - jail.x, dy = p.getY() - jail.y, dz = p.getZ() - jail.z;
                    if (!dim.equals(jail.dim) || dx * dx + dy * dy + dz * dz > jail.radius * jail.radius) {
                        teleport(server, p, jail);
                    }
                }

                if (fullSecond) {
                    if (data.settings.adventureMode && p.gameMode.getGameModeForPlayer() != GameType.ADVENTURE) {
                        p.setGameMode(GameType.ADVENTURE);
                    }
                    if (RejoinConfirm.tick(server, p, ticks)) continue; // Bestaetigung offen: Zeit steht
                    if (pr.remainingSec > 0) {
                        pr.remainingSec--;
                        dirty = true;
                        if (pr.remainingSec == 0) {
                            expired.add(p.getUUID().toString());
                            continue;
                        }
                    }
                    if (data.settings.actionBar) {
                        p.connection.send(new ClientboundSetActionBarTextPacket(Component.literal("§cIm Jail §7– "
                        + (pr.remainingSec < 0 ? "unbefristet" : "noch §f" + Durations.format(pr.remainingSec)))));
                    }
                }
            }
            for (String key : expired) release(server, key, "Zeit abgelaufen");
        }
        if (dirty && ticks % 600 == 0) saveNow(); // Restzeiten alle 30 s sichern
    }

    private static void onJoin(MinecraftServer server, ServerPlayer p) {
        String key = p.getUUID().toString();
        JailData.Prisoner pr = data.prisoners.get(key);
        if (pr == null) return;
        pr.name = p.getName().getString();

        if (pr.pendingRelease) {
            finishRelease(server, p, pr);
            data.prisoners.remove(key);
            saveNow();
            return;
        }
        JailData.Jail jail = data.jails.get(pr.jail);
        if (jail == null) {
            LOG.warn("Jail '{}' von {} existiert nicht mehr", pr.jail, pr.name);
            return;
        }
        enforce(server, p, jail);
        p.sendSystemMessage(msg("§cDu bist im Jail. §7Restzeit: §f" + Durations.format(pr.remainingSec)
            + " §7– Grund: §f" + pr.reason));
        RejoinConfirm.onJoin(server, p, pr, ticks);
    }

    // ================================================================ Helfer

    static JailData.Prisoner active(Player p) {
        JailData.Prisoner pr = data.prisoners.get(p.getUUID().toString());
        return pr != null && !pr.pendingRelease ? pr : null;
    }

    static boolean isJailed(Player p) {
        return active(p) != null;
    }

    /** UUID eines (nicht schon freigelassenen) Gefangenen anhand des Namens. */
    static String findPrisoner(String name) {
        for (Map.Entry<String, JailData.Prisoner> e : data.prisoners.entrySet()) {
            if (!e.getValue().pendingRelease && e.getValue().name.equalsIgnoreCase(name)) return e.getKey();
        }
        return null;
    }

    private static void enforce(MinecraftServer server, ServerPlayer p, JailData.Jail jail) {
        lastInside.remove(p.getUUID());
        teleport(server, p, jail);
        if (data.settings.adventureMode) p.setGameMode(GameType.ADVENTURE);
    }

    static boolean teleport(MinecraftServer server, ServerPlayer p, JailData.Loc loc) {
        ServerLevel target = findLevel(server, loc.dim);
        if (target == null) {
            LOG.warn("Dimension {} nicht gefunden", loc.dim);
            return false;
        }
        if (p.isPassenger()) p.stopRiding();
        p.teleportTo(target, loc.x, loc.y, loc.z, Set.<Relative>of(), loc.yaw, loc.pitch, true);
        p.fallDistance = 0;
        return true;
    }

    static JailData.Loc locOf(ServerPlayer p) {
        JailData.Loc l = new JailData.Loc();
        fill(l, p);
        return l;
    }

    static void fill(JailData.Loc l, ServerPlayer p) {
        l.dim = dimId((ServerLevel) p.level());
        l.x = p.getX(); l.y = p.getY(); l.z = p.getZ();
        l.yaw = p.getYRot(); l.pitch = p.getXRot();
    }

    /** Name des Gelaendes, in dem der Ort liegt, sonst null. */
    static String areaContaining(JailData.Loc l) {
        for (Map.Entry<String, JailData.Area> e : data.areas.entrySet()) {
            if (e.getValue().contains(l)) return e.getKey();
        }
        return null;
    }

    static String dimId(ServerLevel level) {
        return level.dimension().identifier().toString();
    }

    private static ServerLevel findLevel(MinecraftServer server, String id) {
        for (ServerLevel l : server.getAllLevels()) {
            if (dimId(l).equals(id)) return l;
        }
        return null;
    }

    static void saveNow() {
        JailData.save(data);
        dirty = false;
    }

    static Component msg(String text) {
        return Component.literal(PREFIX + text);
    }
}
