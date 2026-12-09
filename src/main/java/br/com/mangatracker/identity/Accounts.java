package br.com.mangatracker.identity;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Transactional;

@Service
public class Accounts implements UserDetailsService {
    private final JdbcClient jdbc;
    private final PasswordEncoder passwords;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public Accounts(JdbcClient jdbc, PasswordEncoder passwords, Clock clock) {
        this.jdbc = jdbc;
        this.passwords = passwords;
        this.clock = clock;
    }

    @Override
    public UserDetails loadUserByUsername(String login) {
        return jdbc.sql("SELECT id, login, password_hash, role, enabled, credential_version FROM app_user WHERE login = :login")
                .param("login", normalize(login)).query((row, index) -> new AccountPrincipal(row.getLong("id"),
                        row.getString("login"), row.getString("password_hash"), row.getString("role"),
                        row.getBoolean("enabled"), row.getInt("credential_version")))
                .optional().orElseThrow(() -> new UsernameNotFoundException("Invalid credentials"));
    }

    public Profile profile(long id) {
        return jdbc.sql("SELECT id, login, role, display_name FROM app_user WHERE id = :id AND enabled")
                .param("id", id)
                .query((row, index) -> new Profile(row.getLong("id"), row.getString("login"), row.getString("role"),
                        row.getString("display_name")))
                .optional().orElseThrow(() -> new UsernameNotFoundException("Invalid credentials"));
    }

    boolean sessionIsCurrent(AccountPrincipal principal) {
        return jdbc.sql("SELECT role FROM app_user WHERE id = :id AND enabled AND credential_version = :version")
                .param("id", principal.id()).param("version", principal.credentialVersion()).query(String.class).optional()
                .map(role -> principal.getAuthorities().stream()
                        .anyMatch(authority -> authority.getAuthority().equals("ROLE_" + role)))
                .orElse(false);
    }

    public List<String> preferredLanguages(long accountId) {
        var languages = jdbc.sql("SELECT language FROM user_preferences WHERE user_id = :id ORDER BY position")
                .param("id", accountId).query(String.class).list();
        return languages.isEmpty() ? List.of("pt-br") : languages;
    }

    @Transactional
    public Profile accept(String token, String login, String password) {
        String normalized = normalize(login);
        if (!normalized.matches("[a-z0-9][a-z0-9._@+-]{2,99}") || !validPassword(password)
                || token == null || !token.matches("[A-Za-z0-9_-]{43}")) {
            throw new InvalidInvitation();
        }
        String role = jdbc.sql("""
                UPDATE invitation SET used_at = :now
                WHERE token_hash = :hash AND recovery_user_id IS NULL AND used_at IS NULL AND expires_at > :now
                RETURNING role
                """).param("now", clock.instant().atOffset(ZoneOffset.UTC)).param("hash", digest(token))
                .query(String.class).optional().orElseThrow(InvalidInvitation::new);
        String hash = passwords.encode(password);
        return jdbc.sql("""
                INSERT INTO app_user (login, password_hash, role) VALUES (:login, :hash, :role)
                ON CONFLICT (login) DO NOTHING RETURNING id
                """).param("login", normalized).param("hash", hash).param("role", role)
                .query(Long.class).optional().map(id -> new Profile(id, normalized, role, null))
                .orElseThrow(InvalidInvitation::new);
    }

    public Invite issue() {
        String token = newToken();
        Instant expires = clock.instant().plusSeconds(86_400);
        jdbc.sql("INSERT INTO invitation (token_hash, expires_at) VALUES (:hash, :expires)")
                .param("hash", digest(token)).param("expires", expires.atOffset(ZoneOffset.UTC)).update();
        return new Invite(token, expires);
    }

    @Transactional
    public Invite issueRecovery(long accountId) {
        lockRecoverableAccount(accountId);
        var now = clock.instant();
        jdbc.sql("UPDATE invitation SET used_at = :now WHERE recovery_user_id = :id AND used_at IS NULL")
                .param("id", accountId).param("now", now.atOffset(ZoneOffset.UTC)).update();
        String token = newToken();
        Instant expires = now.plusSeconds(1_800);
        jdbc.sql("INSERT INTO invitation (token_hash, expires_at, recovery_user_id) VALUES (:hash, :expires, :id)")
                .param("hash", digest(token)).param("expires", expires.atOffset(ZoneOffset.UTC))
                .param("id", accountId).update();
        return new Invite(token, expires);
    }

    @Transactional
    public void recover(String token, String password) {
        if (token == null || !token.matches("[A-Za-z0-9_-]{43}") || !validPassword(password)) {
            throw new InvalidInvitation();
        }
        String hash = digest(token);
        long id = jdbc.sql("SELECT recovery_user_id FROM invitation WHERE token_hash = :hash AND recovery_user_id IS NOT NULL")
                .param("hash", hash).query(Long.class).optional().orElseThrow(InvalidInvitation::new);
        lockRecoverableAccount(id);
        var now = clock.instant().atOffset(ZoneOffset.UTC);
        int used = jdbc.sql("""
                UPDATE invitation SET used_at = :now
                WHERE token_hash = :hash AND used_at IS NULL AND expires_at > :now
                """).param("hash", hash).param("now", now).update();
        if (used != 1) {
            throw new InvalidInvitation();
        }
        jdbc.sql("""
                UPDATE app_user SET password_hash = :password, credential_version = credential_version + 1 WHERE id = :id
                """).param("password", passwords.encode(password)).param("id", id).update();
    }

    @Scheduled(initialDelayString = "PT24H", fixedDelayString = "PT24H")
    public void purgeExpiredInvitations() {
        jdbc.sql("DELETE FROM invitation WHERE expires_at <= :now")
                .param("now", clock.instant().atOffset(ZoneOffset.UTC)).update();
    }

    private void lockRecoverableAccount(long id) {
        jdbc.sql("SELECT id FROM app_user WHERE id = :id AND enabled AND role = 'USER' FOR UPDATE")
                .param("id", id).query(Long.class).optional().orElseThrow(InvalidInvitation::new);
    }

    private String newToken() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static boolean validPassword(String password) {
        return password != null && password.length() >= 12 && password.length() <= 72
                && password.getBytes(StandardCharsets.UTF_8).length <= 72;
    }

    public static String normalize(String login) {
        return login == null ? "" : login.strip().toLowerCase(Locale.ROOT);
    }

    private static String digest(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    public record Profile(long id, String login, String role, String displayName) {}
    public record Invite(String token, Instant expiresAt) {}
    public static class InvalidInvitation extends RuntimeException {}
}
