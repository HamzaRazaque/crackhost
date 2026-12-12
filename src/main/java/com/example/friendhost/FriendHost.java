package com.example.friendhost;

import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.HttpUtil;
import net.minecraft.world.level.GameType;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentSkipListSet;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.literal;

public class FriendHost implements ClientModInitializer {
    static final Set<String> FRIENDS = new ConcurrentSkipListSet<>();
    static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("friendhost.txt");
    static volatile boolean hosting = false;
    static boolean openScreen = false;
    static int ticks = 0;
    static long logStart = 0;

    @Override
    public void onInitializeClient() {
        load();

        // "Friends" button at the top left of the Multiplayer screen
        ScreenEvents.AFTER_INIT.register((mc, screen, w, h) -> {
            if (screen instanceof JoinMultiplayerScreen) {
                Screens.getButtons(screen).add(Button.builder(Component.literal("Friends"),
                    b -> mc.setScreen(new FriendScreen(screen))).bounds(5, 5, 70, 20).build());
            }
        });

        ClientCommandRegistrationCallback.EVENT.register((d, access) -> {
            d.register(literal("host").executes(c -> { toggleHost(); return 1; }));
            d.register(literal("friend")
                .executes(c -> { openScreen = true; return 1; })
                .then(literal("add").then(argument("name", StringArgumentType.word())
                    .executes(c -> { add(StringArgumentType.getString(c, "name")); return 1; })))
                .then(literal("remove").then(argument("name", StringArgumentType.word())
                    .executes(c -> { remove(StringArgumentType.getString(c, "name")); return 1; })))
                .then(literal("link").then(argument("name", StringArgumentType.word())
                    .then(argument("address", StringArgumentType.greedyString()).executes(c -> {
                        Online.HOSTS.put(StringArgumentType.getString(c, "name").toLowerCase(Locale.ROOT),
                            StringArgumentType.getString(c, "address").trim());
                        say("Link saved. Open Friends and click Join.");
                        return 1;
                    }))))
                .then(literal("list")
                    .executes(c -> { say("Friends: " + String.join(", ", FRIENDS)); return 1; })));
        });

        // Open the screen a tick later, after chat has closed
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            if (hosting) {
                ticks++;
                if (ticks % 40 == 0) findLink();
            }
            if (openScreen) {
                openScreen = false;
                mc.setScreen(new FriendScreen(null));
            }
        });

        // Only the owner and friends may stay, and only while hosting is on
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            String name = handler.getPlayer().getGameProfile().name();
            if (name.equalsIgnoreCase(Minecraft.getInstance().getUser().getName())) return;
            boolean allowed = hosting && server.usesAuthentication()
                    && FRIENDS.contains(name.toLowerCase(Locale.ROOT));
            if (!allowed) {
                handler.disconnect(Component.literal("This world is only open to the host's friends."));
            }
        });

        net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents.DISCONNECT
            .register((handler, mc) -> {
                hosting = false;
                Online.stop();
                // Ignore this world's link next time
                try {
                    logStart = Files.size(FabricLoader.getInstance().getGameDir().resolve("logs/latest.log"));
                } catch (IOException e) {
                    logStart = 0;
                }
            });
    }

    static void toggleHost() {
        Minecraft mc = Minecraft.getInstance();
        var server = mc.getSingleplayerServer();
        if (server == null) { say("Open one of your own worlds first."); return; }
        if (hosting) { hosting = false; Online.stop(); say("Hosting OFF. Nobody new can join."); return; }
        if (!server.isPublished()) {
            int port = HttpUtil.getAvailablePort();
            if (!server.publishServer(GameType.SURVIVAL, false, port)) {
                say("Could not open the world.");
                return;
            }
            say("World open on port " + port);
        }
        hosting = true;
        say("Hosting ON. Only your friends can join.");
        if (FabricLoader.getInstance().isModLoaded("e4mc_minecraft")) {
            say("Looking for your e4mc link...");
            findLink();
        } else {
            say("e4mc is not installed, so friends join by IP and port.");
        }
    }

    // e4mc writes "Domain assigned: xxx.e4mc.link" to the game log, so read it from there
    static void findLink() {
        try {
            byte[] log = Files.readAllBytes(FabricLoader.getInstance().getGameDir().resolve("logs/latest.log"));
            int from = logStart <= log.length ? (int) logStart : 0;
            var text = new String(log, from, log.length - from, java.nio.charset.StandardCharsets.ISO_8859_1);
            var found = java.util.regex.Pattern.compile("Domain assigned: ([A-Za-z0-9.-]+\\.e4mc\\.link)").matcher(text);
            String latest = null;
            while (found.find()) latest = found.group(1);
            if (latest != null && !latest.equals(Online.link)) {
                Online.link = latest;
                Online.publish();
                
            }
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    static void add(String name) {
        if (!name.matches("[A-Za-z0-9_]{3,16}")) { say("That is not a valid username."); return; }
        FRIENDS.add(name.toLowerCase(Locale.ROOT));
        save();
        say("Added " + name);
    }

    static void remove(String name) {
        FRIENDS.remove(name.toLowerCase(Locale.ROOT));
        save();
        say("Removed " + name);
    }

    static void say(String text) {
        var player = Minecraft.getInstance().player;
        if (player != null) player.displayClientMessage(Component.literal("[FriendHost] " + text), false);
    }

    static void load() {
        try {
            if (Files.exists(FILE)) FRIENDS.addAll(Files.readAllLines(FILE));
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    static void save() {
        try {
            Files.write(FILE, List.copyOf(FRIENDS));
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    static class FriendScreen extends Screen {
        private final Screen parent;
        private EditBox box;
        private int page = 0;
        private boolean checked = false;

        FriendScreen(Screen parent) {
            super(Component.literal("Friends"));
            this.parent = parent;
        }

        @Override
        public void onClose() { minecraft.setScreen(parent); }

        @Override
        protected void init() {
            int x = width / 2 - 100;
            if (!checked) {
                checked = true;
                Online.refresh(() -> { if (minecraft.screen == this) rebuildWidgets(); });
            }
            box = new EditBox(font, x, 40, 200, 20, Component.literal("Username"));
            box.setMaxLength(16);
            addRenderableWidget(box);
            addRenderableWidget(Button.builder(Component.literal("Add"),
                b -> { add(box.getValue()); rebuildWidgets(); }).bounds(x, 65, 200, 20).build());

            int perPage = Math.max(1, (height - 165) / 22);
            int pages = Math.max(1, (FRIENDS.size() + perPage - 1) / perPage);
            page = Math.min(page, pages - 1);
            int y = 90;
            for (String friend : FRIENDS.stream().skip((long) page * perPage).limit(perPage).toList()) {
                addRenderableWidget(Button.builder(Component.literal(friend + "  [Remove]"),
                    b -> { remove(friend); rebuildWidgets(); }).bounds(x, y, 140, 20).build());
                String link = Online.HOSTS.get(friend);
                Button join = Button.builder(Component.literal(link == null ? "No link" : "Join"),
                    b -> ConnectScreen.startConnecting(this, minecraft, ServerAddress.parseString(link),
                        new ServerData(friend, link, ServerData.Type.OTHER), false, null))
                    .bounds(x + 145, y, 55, 20).build();
                join.active = link != null && minecraft.level == null;
                addRenderableWidget(join);
                y += 22;
            }

            if (pages > 1) {
                addRenderableWidget(Button.builder(Component.literal("Next page " + (page + 1) + "/" + pages),
                    b -> { page = (page + 1) % pages; rebuildWidgets(); }).bounds(x, height - 74, 200, 20).build());
            }
            if (minecraft.getSingleplayerServer() != null) {
                addRenderableWidget(Button.builder(Component.literal(hosting ? "Hosting: ON" : "Hosting: OFF"),
                    b -> { toggleHost(); rebuildWidgets(); }).bounds(x, height - 52, 200, 20).build());
            }
            addRenderableWidget(Button.builder(Component.literal("Back"),
                b -> onClose()).bounds(x, height - 30, 200, 20).build());
        }

        @Override
        public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
            super.render(g, mouseX, mouseY, delta);
            g.drawCenteredString(font, title, width / 2, 20, 0xFFFFFFFF);
        }
    }
}
