package com.example.friendhost;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** No online service: links are shared by hand. */
public class Online {
    static final Map<String, String> HOSTS = new ConcurrentHashMap<>();
    static volatile String link = "";

    static void publish() {
        net.minecraft.client.Minecraft.getInstance().keyboardHandler.setClipboard(link);
        FriendHost.say("Link copied. Send it to your friends: " + link);
    }

    static void stop() { link = ""; }

    static void refresh(Runnable done) { done.run(); }
}
