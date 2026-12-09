package br.com.mangatracker.identity;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class AccountData {
    private final JdbcClient jdbc;
    private final Accounts accounts;
    private final PasswordEncoder passwords;
    private final List<PersonalDataSection> sections;

    AccountData(JdbcClient jdbc, Accounts accounts, PasswordEncoder passwords, List<PersonalDataSection> sections) {
        this.jdbc = jdbc;
        this.accounts = accounts;
        this.passwords = passwords;
        this.sections = List.copyOf(sections);
    }

    Accounts.Profile update(long id, String displayName) {
        String name = displayName == null ? null : displayName.strip();
        if (name != null && name.length() > 80) {
            throw new InvalidData();
        }
        jdbc.sql("UPDATE app_user SET display_name = :name WHERE id = :id AND enabled")
                .param("id", id).param("name", name == null || name.isEmpty() ? null : name, java.sql.Types.VARCHAR).update();
        return accounts.profile(id);
    }

    Preferences preferences(long id) {
        return new Preferences(accounts.preferredLanguages(id));
    }

    @Transactional
    public Preferences preferences(long id, List<String> requested) {
        if (requested == null || requested.isEmpty() || requested.size() > 5 || requested.stream().anyMatch(
                language -> language == null || !language.strip().matches("(?i)[a-z]{2,3}(-[a-z0-9]{2,8})?"))) {
            throw new InvalidData();
        }
        var normalized = requested.stream().map(language -> language.strip().toLowerCase(Locale.ROOT)).distinct().toList();
        lockAccount(id);
        jdbc.sql("DELETE FROM user_preferences WHERE user_id = :id").param("id", id).update();
        for (int index = 0; index < normalized.size(); index++) {
            jdbc.sql("INSERT INTO user_preferences (user_id, language, position) VALUES (:id, :language, :position)")
                    .param("id", id).param("language", normalized.get(index)).param("position", index).update();
        }
        return new Preferences(normalized);
    }

    @Transactional(readOnly = true)
    public Export export(long id) {
        return new Export(accounts.profile(id), preferences(id), sections.stream().collect(
                Collectors.toUnmodifiableMap(PersonalDataSection::name, section -> section.exportFor(id))));
    }

    @Transactional
    public void delete(long id, String password) {
        if (!Accounts.validPassword(password) || !passwords.matches(password, lockAccount(id))) {
            throw new InvalidData();
        }
        jdbc.sql("DELETE FROM app_user WHERE id = :id").param("id", id).update();
    }

    private String lockAccount(long id) {
        return jdbc.sql("SELECT password_hash FROM app_user WHERE id = :id AND enabled FOR UPDATE")
                .param("id", id).query(String.class).optional()
                .orElseThrow(() -> new UsernameNotFoundException("Account unavailable"));
    }

    record Preferences(List<String> languages) {}
    record Export(Accounts.Profile profile, Preferences preferences, Map<String, List<?>> activity) {}
    static class InvalidData extends RuntimeException {}
}
