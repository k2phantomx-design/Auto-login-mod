package dox.autoauth;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ServerInfo;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

public class AutoAuthMod implements ClientModInitializer {

    public static class Config {
        // Used on servers that have no entry below. Mod does nothing while this is CHANGE_ME.
        public String defaultPassword = "CHANGE_ME";
        // Per-server passwords: "server address" -> "password"
        public Map<String, String> servers = new LinkedHashMap<>();
    }

    private static final int SEND_DELAY = 20;   // 1 s after the prompt appears
    private static final int COOLDOWN = 60;     // ignore repeated prompts for 3 s
    private static final int MAX_ATTEMPTS = 3;  // per join, so it never spams the server

    private Config cfg = new Config();
    private int tickCounter = 0;
    private int lastSendTick = -1000;
    private int attempts = 0;
    private String lastCmd = "";
    private String pendingCmd = null;
    private int pendingTicks = 0;

    @Override
    public void onInitializeClient() {
        cfg = loadConfig();

        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
            attempts = 0;
            lastCmd = "";
            pendingCmd = null;
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> pendingCmd = null);

        // Only server/system messages are read, never other players' chat
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (!overlay) handle(message.getString());
        });

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            tickCounter++;
            if (pendingCmd != null && client.getNetworkHandler() != null && client.player != null) {
                if (--pendingTicks < 0) {
                    client.getNetworkHandler().sendChatCommand(pendingCmd);
                    lastCmd = pendingCmd;
                    pendingCmd = null;
                }
            }
        });
    }

    private void handle(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        boolean hasLogin = lower.contains("/login");
        boolean hasRegister = lower.contains("/register");
        if (!hasLogin && !hasRegister) return;
        if (attempts >= MAX_ATTEMPTS || pendingCmd != null) return;
        if (tickCounter - lastSendTick < COOLDOWN) return;

        String pw = passwordForCurrentServer();
        if (pw == null) return;

        String cmd;
        if (hasLogin) {
            // If a message offers both, try login first
            cmd = "login " + pw;
        } else {
            boolean twice = needsConfirm(lower);
            // If a single-password register was already tried and the server asks again, use double
            if (lastCmd.startsWith("register ") && lastCmd.equals("register " + pw)) twice = true;
            cmd = twice ? "register " + pw + " " + pw : "register " + pw;
        }

        attempts++;
        lastSendTick = tickCounter;
        pendingCmd = cmd;
        pendingTicks = SEND_DELAY;
    }

    // Guess whether the server wants "/register pass pass" (confirm) or just "/register pass"
    private boolean needsConfirm(String lower) {
        int i = lower.indexOf("/register");
        String rest = lower.substring(i + "/register".length());
        int nl = rest.indexOf('\n');
        if (nl >= 0) rest = rest.substring(0, nl);
        return rest.contains("confirm") || rest.contains("repeat") || rest.contains("again")
                || count(rest, "<") >= 2 || count(rest, "[") >= 2 || count(rest, "password") >= 2;
    }

    private int count(String s, String sub) {
        int c = 0, idx = 0;
        while ((idx = s.indexOf(sub, idx)) >= 0) { c++; idx += sub.length(); }
        return c;
    }

    private String passwordForCurrentServer() {
        ServerInfo info = MinecraftClient.getInstance().getCurrentServerEntry();
        if (info == null) return null; // singleplayer: do nothing
        String addr = info.address.toLowerCase(Locale.ROOT);
        int colon = addr.indexOf(':');
        if (colon >= 0) addr = addr.substring(0, colon);

        for (Map.Entry<String, String> e : cfg.servers.entrySet()) {
            String key = e.getKey().toLowerCase(Locale.ROOT).trim();
            if (addr.equals(key) || addr.endsWith("." + key)) return e.getValue();
        }
        if (cfg.defaultPassword == null || cfg.defaultPassword.isBlank()
                || cfg.defaultPassword.equals("CHANGE_ME")) return null;
        return cfg.defaultPassword;
    }

    private Config loadConfig() {
        Gson gson = new GsonBuilder().setPrettyPrinting().create();
        Path file = FabricLoader.getInstance().getConfigDir().resolve("autoauth.json");
        try {
            if (Files.exists(file)) {
                Config c = gson.fromJson(Files.readString(file), Config.class);
                if (c != null) return c;
            }
            Config c = new Config();
            c.servers.put("play.lalamc.fun", "WinnerDox7@pro");
            Files.writeString(file, gson.toJson(c));
            return c;
        } catch (Exception e) {
            e.printStackTrace();
            return new Config();
        }
    }
}
