package me.mustik.telegram;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;

public class MustikTelegram extends JavaPlugin {

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private String api;
    private Thread poller;
    private volatile boolean running;
    private File dataFile;
    private YamlConfiguration data;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        dataFile = new File(getDataFolder(), "claims.yml");
        data = YamlConfiguration.loadConfiguration(dataFile);
        String token = getConfig().getString("token", "").trim();
        if (!token.matches("\\d+:[A-Za-z0-9_-]+")) {
            getLogger().warning("Впиши токен бота в plugins/MustikTelegram/config.yml и перезапусти сервер.");
            return;
        }
        api = "https://api.telegram.org/bot" + token + "/";
        running = true;
        poller = new Thread(this::poll, "MustikTelegram");
        poller.setDaemon(true);
        poller.start();
    }

    @Override
    public void onDisable() {
        running = false;
        if (poller != null) poller.interrupt();
    }

    private String call(String method) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(api + method))
                .timeout(Duration.ofSeconds(40)).build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) throw new IOException("код " + response.statusCode());
        return response.body();
    }

    private void poll() {
        long offset = 0;
        while (running) {
            try {
                JsonObject answer = JsonParser.parseString(call("getUpdates?timeout=25&offset=" + offset))
                        .getAsJsonObject();
                for (JsonElement element : answer.getAsJsonArray("result")) {
                    JsonObject update = element.getAsJsonObject();
                    offset = update.get("update_id").getAsLong() + 1;
                    if (!update.has("message")) continue;
                    JsonObject message = update.getAsJsonObject("message");
                    if (!message.has("text") || !message.has("from")) continue;
                    JsonObject chat = message.getAsJsonObject("chat");
                    if (!chat.get("type").getAsString().equals("private")) continue;
                    long chatId = chat.get("id").getAsLong();
                    long userId = message.getAsJsonObject("from").get("id").getAsLong();
                    String text = message.get("text").getAsString().trim();
                    // с сервером работаем только из главного потока
                    Bukkit.getScheduler().runTask(this, () -> reply(chatId, handle(userId, text)));
                }
            } catch (InterruptedException e) {
                return;
            } catch (Exception e) {
                if (!running) return;
                // адрес не пишем в лог, в нём токен
                getLogger().warning("Ошибка Telegram: " + e.getClass().getSimpleName() + " " + e.getMessage());
                try {
                    Thread.sleep(5000);
                } catch (InterruptedException stop) {
                    return;
                }
            }
        }
    }

    private String handle(long userId, String text) {
        String ip = getConfig().getString("ip");
        if (text.equals("/start")) {
            return "Привет! IP сервера: " + ip + "\n\nНапиши свой ник из Minecraft и получи Copper на 3 дня.";
        }
        if (text.equals("/ip")) return "IP сервера: " + ip;
        if (!text.matches("[A-Za-z0-9_]{3,16}")) return "Напиши только свой ник из Minecraft, например Steve_123.";

        String nick = text.toLowerCase(Locale.ROOT);
        if (data.contains("users." + userId)) return "Ты уже получал Copper. IP: " + ip;
        if (data.contains("nicks." + nick)) return "На этот ник Copper уже выдавали.";
        if (Bukkit.getPlayerExact(text) == null && Bukkit.getOfflinePlayerIfCached(text) == null) {
            return "Такой игрок ещё не заходил. Сначала зайди на " + ip + ", потом напиши ник снова.";
        }
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "rank temp " + text + " copper 3");
        File ranks = new File(getDataFolder().getParentFile(), "MustikDonate/players.yml");
        if (YamlConfiguration.loadConfiguration(ranks).getLong(nick + ".temp.COPPER") <= System.currentTimeMillis()) {
            return "Не получилось выдать донат. Сообщи админу.";
        }
        data.set("users." + userId, nick);
        data.set("nicks." + nick, userId);
        try {
            data.save(dataFile);
        } catch (IOException e) {
            getLogger().severe("Не удалось сохранить claims.yml: " + e.getMessage());
        }
        return "Готово! " + text + " получил Copper на 3 дня. IP: " + ip;
    }

    private void reply(long chatId, String text) {
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            try {
                call("sendMessage?chat_id=" + chatId + "&text=" + URLEncoder.encode(text, StandardCharsets.UTF_8));
            } catch (IOException e) {
                getLogger().warning("Не удалось ответить в Telegram: " + e.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }
}
