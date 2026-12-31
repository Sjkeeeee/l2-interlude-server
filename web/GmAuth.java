import com.eatthepath.otp.TimeBasedOneTimePasswordGenerator;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.regex.Pattern;

final class GmAuth {
    private static final Pattern LOGIN = Pattern.compile("[a-z0-9_.-]{3,32}");
    private static final Pattern CODE = Pattern.compile("[0-9]{6}");
    private static final HexFormat HEX = HexFormat.of();
    private static final int ITERATIONS = 600_000;
    private static final TimeBasedOneTimePasswordGenerator TOTP = new TimeBasedOneTimePasswordGenerator();
    private static final long STEP = TOTP.getTimeStep().toSeconds();
    private static final Account MISSING = new Account(new byte[16], new byte[32], new byte[20]);

    private final Map<String, Account> accounts;

    GmAuth(Path configuration) throws IOException {
        if (!Files.isRegularFile(configuration) || Files.size(configuration) > 64 * 1024) {
            throw new IllegalArgumentException("Файл пользователей GM отсутствует или превышает допустимый размер.");
        }
        var parsed = new HashMap<String, Account>();
        for (String line : Files.readAllLines(configuration)) {
            if (line.isBlank() || line.stripLeading().startsWith("#")) {
                continue;
            }
            String[] fields = line.split("\\t", -1);
            if (fields.length != 5 || !LOGIN.matcher(fields[0]).matches() || !"GM".equals(fields[1])) {
                throw new IllegalArgumentException("Проверьте имя и роль в файле пользователей GM.");
            }
            Account account;
            try {
                account = new Account(HEX.parseHex(fields[2]), HEX.parseHex(fields[3]), HEX.parseHex(fields[4]));
            } catch (IllegalArgumentException invalid) {
                throw new IllegalArgumentException("Неверный формат учётных данных GM.");
            }
            if (account.salt().length != 16 || account.hash().length != 32 || account.totp().length != 20
                    || parsed.putIfAbsent(fields[0], account) != null) {
                throw new IllegalArgumentException("Неверные или повторяющиеся учётные данные GM.");
            }
        }
        if (parsed.isEmpty()) {
            throw new IllegalArgumentException("Добавьте хотя бы одного пользователя GM.");
        }
        accounts = Map.copyOf(parsed);
    }

    long check(String login, String password, String code, Instant now) throws GeneralSecurityException {
        if (!LOGIN.matcher(login).matches() || password.length() < 12 || password.length() > 128 || !CODE.matcher(code).matches()) {
            return -1;
        }
        Account account = accounts.getOrDefault(login, MISSING);
        var parameters = new PBEKeySpec(password.toCharArray(), account.salt(), ITERATIONS, 256);
        final byte[] derived;
        try {
            derived = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(parameters).getEncoded();
        } finally {
            parameters.clearPassword();
        }
        if (!MessageDigest.isEqual(derived, account.hash()) || account == MISSING) {
            return -1;
        }
        final long current = now.getEpochSecond() / STEP;
        var key = new SecretKeySpec(account.totp(), TOTP.getAlgorithm());
        for (long step = current + 1; step >= current - 1; --step) {
            String expected = TOTP.generateOneTimePasswordString(key, Instant.ofEpochSecond(step * STEP));
            if (MessageDigest.isEqual(expected.getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                    code.getBytes(java.nio.charset.StandardCharsets.US_ASCII))) {
                return step;
            }
        }
        return -1;
    }

    private record Account(byte[] salt, byte[] hash, byte[] totp) {}
}
