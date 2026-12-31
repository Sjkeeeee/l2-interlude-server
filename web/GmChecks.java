import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.HexFormat;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

public final class GmChecks {
    public static void main(String[] args) throws Exception {
        final var random = new SecureRandom();
        final byte[] salt = new byte[16];
        final byte[] passwordBytes = new byte[24];
        random.nextBytes(salt);
        random.nextBytes(passwordBytes);
        final HexFormat hex = HexFormat.of();
        final String password = hex.formatHex(passwordBytes);
        final byte[] hash = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(new PBEKeySpec(password.toCharArray(), salt, 600_000, 256)).getEncoded();
        final byte[] rfcKey = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);
        final var file = Files.createTempFile("l2dex-gm-check-", ".tsv");
        try {
            Files.writeString(file, String.join("\t", "moderator", "GM", hex.formatHex(salt), hex.formatHex(hash), hex.formatHex(rfcKey)));
            final var auth = new GmAuth(file);
            final Instant time = Instant.ofEpochSecond(59);
            check(auth.check("moderator", password, "287082", time) == 1);
            check(auth.check("moderator", password + "x", "287082", time) < 0);
            check(auth.check("moderator", password, "287082", time.plusSeconds(61)) < 0);
            check(auth.check("gameaccount", password, "287082", time) < 0);
            Files.writeString(file, Files.readString(file).replace("\tGM\t", "\tPLAYER\t"));
            try {
                new GmAuth(file);
                throw new AssertionError("Non-GM role accepted");
            } catch (IllegalArgumentException expected) {
                // The normal game role must have no access to the GM panel.
            }
        } finally {
            Files.deleteIfExists(file);
        }
        final var limiter = new Registration.RateLimit(2);
        check(limiter.allow("127.0.0.1"));
        check(limiter.allow("127.0.0.1"));
        check(!limiter.allow("127.0.0.1"));
        check(limiter.allow("127.0.0.2"));
        System.out.println("Роль GM, TOTP и лимит входа проверены.");
    }

    private static void check(boolean condition) {
        if (!condition) {
            throw new AssertionError("GM check failed");
        }
    }
}
