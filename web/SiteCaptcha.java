import com.mysql.cj.xdevapi.JsonLiteral;
import com.mysql.cj.xdevapi.JsonParser;
import com.mysql.cj.xdevapi.JsonString;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;

final class SiteCaptcha {
    private static final URI VERIFY = URI.create("https://challenges.cloudflare.com/turnstile/v0/siteverify");
    private static final String ACTION = "registration";
    private final String secret;
    private final String host;
    private final HttpClient client;
    private final LinkedHashMap<String, Long> redemptions = new LinkedHashMap<>();

    SiteCaptcha(String secret, String host) {
        this.secret = secret;
        this.host = host;
        client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    }

    boolean verify(String token, String address) throws IOException, InterruptedException {
        if (secret.isBlank() || !reserve(token)) {
            return false;
        }
        final String form = "secret=" + encode(secret) + "&response=" + encode(token) + "&remoteip=" + encode(address);
        final var request = HttpRequest.newBuilder(VERIFY).timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)).build();
        final var pending = client.sendAsync(request, info -> HttpResponse.BodySubscribers.limiting(
                HttpResponse.BodySubscribers.ofByteArray(), 8192));
        try {
            final var response = pending.get(6, java.util.concurrent.TimeUnit.SECONDS);
            return response.statusCode() == 200 && accepted(new String(response.body(), StandardCharsets.UTF_8), host);
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
            throw new IOException("Проверка CAPTCHA временно недоступна.");
        } finally {
            pending.cancel(true);
        }
    }

    synchronized boolean reserve(String token) {
        if (token.isEmpty() || token.length() > 2048) {
            return false;
        }
        final long now = Instant.now().getEpochSecond();
        while (!redemptions.isEmpty() && redemptions.firstEntry().getValue() <= now) {
            redemptions.pollFirstEntry();
        }
        if (redemptions.size() >= 4096 || redemptions.containsKey(token)) {
            return false;
        }
        redemptions.put(token, now + 300);
        return true;
    }

    static boolean accepted(String json, String host) {
        try {
            final var fields = JsonParser.parseDoc(json);
            return fields.get("success") == JsonLiteral.TRUE
                    && fields.get("hostname") instanceof JsonString hostname
                    && host.equalsIgnoreCase(hostname.getString())
                    && fields.get("action") instanceof JsonString action
                    && ACTION.equals(action.getString());
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
