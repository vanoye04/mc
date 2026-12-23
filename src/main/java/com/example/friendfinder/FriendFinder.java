package com.example.friendfinder;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.network.chat.Component;
import net.minecraft.util.ARGB;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Matcher;

public class FriendFinder implements ClientModInitializer {
    private static final Logger LOGGER = LoggerFactory.getLogger("friendfinder");

    static final int TRACK_COLOR = 0xFF3030;   // tracked people: red
    static final int NEARBY_COLOR = 0x40FF40;  // everyone mode: green
    static final int MAX_TRACKED = 16;
    static final int DEFAULT_RADIUS = 64;
    private static final long REQUEST_TIMEOUT_MS = 30_000;
    private static final long ANSWER_COOLDOWN_MS = 5_000;

    /** One drawn entity: its tracer colour. Rebuilt every tick, never mutated. */
    private record Target(Player player, int color) {}

    /** A request we sent and are waiting on. */
    private record Pending(String nonce, long sentAt) {}

    // Written on the main thread, read by the render thread and the mixin: always replaced, never edited.
    private static volatile List<Target> targets = List.of();
    private static volatile Map<UUID, Integer> glowColors = Map.of();

    // Main-thread state only.
    private final Path file = FabricLoader.getInstance().getConfigDir().resolve("friendfinder.txt");
    private final Set<String> friends = new TreeSet<>();           // saved, lower case
    private final Map<String, String> tracked = new LinkedHashMap<>(); // key -> name as typed
    private final Map<String, Pending> pending = new HashMap<>();
    private final Map<String, Long> lastAnswer = new HashMap<>();
    private boolean everyone;
    private int everyoneRadius = DEFAULT_RADIUS;

    /** Used by EntityMixin. Returns the glow/tracer colour for an entity, or null if it should not glow. */
    public static Integer glowColorOf(Entity entity) {
        return glowColors.get(entity.getUUID());
    }

    @Override
    public void onInitializeClient() {
        load();

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, context) -> dispatcher.register(
            ClientCommands.literal("ff")
                .then(ClientCommands.literal("add")
                    .then(ClientCommands.argument("name", StringArgumentType.word())
                        .executes(c -> addFriend(StringArgumentType.getString(c, "name")))))
                .then(ClientCommands.literal("remove")
                    .then(ClientCommands.argument("name", StringArgumentType.word())
                        .executes(c -> removeFriend(StringArgumentType.getString(c, "name")))))
                .then(ClientCommands.literal("list").executes(c -> listStatus()))
                .then(ClientCommands.literal("track")
                    .then(ClientCommands.argument("names", StringArgumentType.greedyString())
                        .executes(c -> track(StringArgumentType.getString(c, "names")))))
                .then(ClientCommands.literal("untrack")
                    .then(ClientCommands.argument("names", StringArgumentType.greedyString())
                        .executes(c -> untrack(StringArgumentType.getString(c, "names")))))
                .then(ClientCommands.literal("clear").executes(c -> clearTracked()))
                .then(ClientCommands.literal("where")
                    .then(ClientCommands.argument("name", StringArgumentType.word())
                        .executes(c -> where(StringArgumentType.getString(c, "name")))))
                .then(ClientCommands.literal("everyone")
                    .executes(c -> setEveryone(!everyone, everyoneRadius))
                    .then(ClientCommands.literal("off").executes(c -> setEveryone(false, everyoneRadius)))
                    .then(ClientCommands.argument("radius", IntegerArgumentType.integer(1, 512))
                        .executes(c -> setEveryone(true, IntegerArgumentType.getInteger(c, "radius")))))
        ));

        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
        LevelExtractionEvents.END_EXTRACTION.register(FriendFinder::drawTracers);

        // Whispers arrive as chat on vanilla servers and as system messages on many plugin servers.
        ClientReceiveMessageEvents.CHAT.register((message, signed, sender, params, time) -> onChat(message));
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (!overlay) onChat(message);
        });
    }

    // ---------- commands ----------

    private int addFriend(String name) {
        if (!validName(name)) return invalid(name);
        friends.add(key(name));
        save();
        say(name + " added. They get an automatic answer when they ask where you are.");
        return 1;
    }

    private int removeFriend(String name) {
        if (!validName(name)) return invalid(name);
        friends.remove(key(name));
        save();
        say(name + " removed.");
        return 1;
    }

    private int listStatus() {
        say("Friends: " + (friends.isEmpty() ? "none" : String.join(", ", friends)));
        say("Tracking: " + (tracked.isEmpty() ? "nobody" : String.join(", ", tracked.values()))
                + " | Everyone mode: " + (everyone ? "on, radius " + everyoneRadius : "off"));
        return 1;
    }

    private int track(String input) {
        LocalPlayer me = Minecraft.getInstance().player;
        if (me == null) return 0;
        for (String name : names(input)) {
            if (!validName(name)) { invalid(name); continue; }
            if (name.equalsIgnoreCase(myName(me))) { say("That's you."); continue; }
            if (!tracked.containsKey(key(name)) && tracked.size() >= MAX_TRACKED) {
                say("You can track up to " + MAX_TRACKED + " people.");
                break;
            }
            tracked.put(key(name), name);
            if (find(Minecraft.getInstance(), name) != null) {
                say(name + " is nearby. Tracer on.");
            } else {
                request(me, name);
                say(name + " is out of range. Asked for their position.");
            }
        }
        return 1;
    }

    private int untrack(String input) {
        for (String name : names(input)) {
            if (tracked.remove(key(name)) != null) say(name + " no longer tracked.");
            else say(name + " is not being tracked.");
        }
        return 1;
    }

    private int clearTracked() {
        tracked.clear();
        say("Stopped tracking everyone.");
        return 1;
    }

    private int where(String name) {
        LocalPlayer me = Minecraft.getInstance().player;
        if (me == null) return 0;
        if (!validName(name)) return invalid(name);
        Player other = find(Minecraft.getInstance(), name);
        if (other != null) {
            say(name + " is at X=" + other.getBlockX() + " Y=" + other.getBlockY() + " Z=" + other.getBlockZ());
        } else {
            request(me, name);
            say(name + " is out of range. Asked for their position.");
        }
        return 1;
    }

    private int setEveryone(boolean on, int radius) {
        everyone = on;
        everyoneRadius = radius;
        say(on ? "Everyone within " + radius + " blocks now glows with a green tracer."
               : "Everyone mode off.");
        return 1;
    }

    // ---------- per tick: decide what glows and where tracers go ----------

    private void tick(Minecraft client) {
        LocalPlayer me = client.player;
        if (me == null || client.level == null) {
            // Not in a world: forget session state so nothing carries over to the next server.
            targets = List.of();
            glowColors = Map.of();
            pending.clear();
            tracked.clear();
            return;
        }

        long now = now();
        pending.values().removeIf(p -> now - p.sentAt() > REQUEST_TIMEOUT_MS);

        List<Target> list = new ArrayList<>();
        Map<UUID, Integer> colors = new HashMap<>();
        for (Player other : client.level.players()) {
            if (other == me) continue;
            int color;
            if (tracked.containsKey(key(other.getGameProfile().name()))) {
                color = TRACK_COLOR;
            } else if (everyone && me.distanceTo(other) <= everyoneRadius) {
                color = NEARBY_COLOR;
            } else {
                continue;
            }
            list.add(new Target(other, color));
            colors.put(other.getUUID(), color);
        }
        targets = List.copyOf(list);
        glowColors = Map.copyOf(colors);
    }

    // ---------- every frame: draw the tracers ----------

    private static void drawTracers(LevelExtractionContext context) {
        List<Target> list = targets;
        if (list.isEmpty()) return;

        float partialTick = context.deltaTracker().getGameTimeDeltaPartialTick(false);
        var forward = context.camera().forwardVector();
        // A point straight ahead of the camera, so every line starts under the crosshair.
        Vec3 from = context.camera().position()
                .add(forward.x() * 2.0, forward.y() * 2.0, forward.z() * 2.0);

        try (var ignored = context.levelRenderer().collectPerFrameRenderThreadGizmos()) {
            for (Target target : list) {
                Player p = target.player();
                if (p.isRemoved()) continue;
                Vec3 to = p.getPosition(partialTick).add(0, p.getBbHeight() / 2, 0);
                Gizmos.line(from, to, ARGB.opaque(target.color()), 2.0F).setAlwaysOnTop();
            }
        }
    }

    // ---------- chat: the protocol ----------

    private void onChat(Component message) {
        LocalPlayer me = Minecraft.getInstance().player;
        if (me == null) return;

        // Only private messages count. Public chat never matches, so strangers can't trigger replies.
        Matcher whisper = Protocol.WHISPER.matcher(message.getString());
        if (!whisper.matches()) return;
        String from = whisper.group(1);     // the server's name for the sender, not a name typed in the body
        String body = whisper.group(2);
        if (from.equalsIgnoreCase(myName(me))) return;

        Matcher request = Protocol.REQUEST.matcher(body);
        if (request.matches()) {
            // The requester named in the body must be the one who actually whispered.
            if (request.group(1).equalsIgnoreCase(from)) answer(me, from, request.group(2));
            return;
        }

        Matcher reply = Protocol.REPLY.matcher(body);
        if (reply.matches() && reply.group(1).equalsIgnoreCase(from)) receive(from, reply);
    }

    private void answer(LocalPlayer me, String to, String nonce) {
        String k = key(to);
        if (!friends.contains(k)) return;  // strangers get no reply at all

        long now = now();
        if (now - lastAnswer.getOrDefault(k, 0L) < ANSWER_COOLDOWN_MS) return;
        lastAnswer.put(k, now);

        me.connection.sendCommand(String.format("msg %s FF-POS %s %s %d %d %d %s",
                to, myName(me), nonce, me.getBlockX(), me.getBlockY(), me.getBlockZ(),
                me.level().dimension().identifier()));
        say(to + " asked for your position. Sent.");
    }

    private void receive(String from, Matcher reply) {
        String k = key(from);
        Pending p = pending.get(k);
        if (p == null || !p.nonce().equals(reply.group(2)) || now() - p.sentAt() > REQUEST_TIMEOUT_MS) return;
        pending.remove(k);
        say(from + " is at X=" + reply.group(3) + " Y=" + reply.group(4) + " Z=" + reply.group(5)
                + " (" + reply.group(6) + ")");
    }

    private void request(LocalPlayer me, String name) {
        String nonce = Protocol.nonce();
        pending.put(key(name), new Pending(nonce, now()));
        me.connection.sendCommand("msg " + name + " Where are you? FF-REQ " + myName(me) + " " + nonce);
    }

    // ---------- helpers ----------

    private static Player find(Minecraft client, String name) {
        if (client.level == null || client.player == null) return null;
        for (Player other : client.level.players()) {
            if (other != client.player && other.getGameProfile().name().equalsIgnoreCase(name)) return other;
        }
        return null;
    }

    private static List<String> names(String input) {
        List<String> out = new ArrayList<>();
        for (String part : input.trim().split("\\s+")) {
            if (!part.isEmpty()) out.add(part);
        }
        return out;
    }

    private static boolean validName(String name) {
        return Protocol.VALID_NAME.matcher(name).matches();
    }

    private static int invalid(String name) {
        say("'" + name + "' is not a valid name (3-16 letters, digits or underscores).");
        return 0;
    }

    private static String myName(LocalPlayer me) {
        return me.getGameProfile().name();
    }

    private static String key(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    private static long now() {
        return System.currentTimeMillis();
    }

    private static void say(String text) {
        LocalPlayer me = Minecraft.getInstance().player;
        if (me != null) me.sendSystemMessage(Component.literal("[FriendFinder] " + text));
    }

    private void load() {
        try {
            if (Files.exists(file)) {
                for (String line : Files.readAllLines(file)) {
                    String n = line.trim();
                    if (validName(n)) friends.add(key(n));
                }
            }
        } catch (IOException e) {
            LOGGER.error("Could not read friend list", e);
        }
    }

    private void save() {
        try {
            Files.write(file, friends);
        } catch (IOException e) {
            LOGGER.error("Could not save friend list", e);
        }
    }
}
