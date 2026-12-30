import com.mysql.cj.xdevapi.JsonParser;

import java.nio.file.Files;
import java.util.List;
import java.util.Map;

final class SiteChecks {
    public static void main(String[] args) throws Exception {
        check(Registration.gamePasswordHash("abc").equals("qZk+NkcGgWq6PiVxeFDCbJzQ2J0="), "Хеш LoginServer");
        check(Registration.validEmail("") && Registration.validEmail("player+mail@example.org")
                && !Registration.validEmail("player@example") && !Registration.validEmail("a\nb@example.org"), "Поле email");
        check(SiteCaptcha.accepted("""
                {"success":true,"hostname":"site.example.org","action":"registration"}
                """, "site.example.org"), "Положительный ответ CAPTCHA");
        for (String response : List.of("""
                {"success":false,"hostname":"site.example.org","action":"registration"}
                """, """
                {"success":true,"hostname":"other.example.org","action":"registration"}
                """, """
                {"success":true,"hostname":"site.example.org","action":"other"}
                """, "не JSON")) {
            check(!SiteCaptcha.accepted(response, "site.example.org"), "Отказ CAPTCHA");
        }
        var captcha = new SiteCaptcha("", "site.example.org");
        check(!captcha.reserve("") && !captcha.reserve("a".repeat(2049)), "Ограничение токена");
        check(captcha.reserve("fixture") && !captcha.reserve("fixture"), "Единственный приём токена");
        var events = Files.createTempDirectory("site-checks-");
        try {
            Registration.createdEvent(events);
            try (var files = Files.list(events)) {
                var path = files.findFirst().orElseThrow();
                var event = JsonParser.parseDoc(Files.readString(path));
                check(event.keySet().equals(java.util.Set.of("id", "type", "at"))
                        && path.getFileName().toString().endsWith(".json"), "Анонимное событие");
                Files.delete(path);
            }
        } finally {
            Files.deleteIfExists(events);
        }
        var data = new SiteData(Map.of("SITE_LOGIN_PORT", "1", "SITE_GAME_PORT", "1"));
        check(JsonParser.parseDoc(data.status()).containsKey("online"), "Схема статуса");
        for (String type : List.of("level", "pvp", "pk", "clans", "castles", "heroes")) {
            check(data.rank(type) == null, "Недоступная таблица не выдаёт ложные данные");
        }
        System.out.println("Проверки сайта пройдены.");
    }

    private static void check(boolean condition, String name) {
        if (!condition) {
            throw new AssertionError(name);
        }
    }
}
