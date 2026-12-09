package br.com.mangatracker.identity;

import java.util.List;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.User;

public final class AccountPrincipal extends User {
    private final long id;
    private final int credentialVersion;

    AccountPrincipal(long id, String login, String passwordHash, String role, boolean enabled, int credentialVersion) {
        super(login, passwordHash, enabled, true, true, true, List.of(new SimpleGrantedAuthority("ROLE_" + role)));
        this.id = id;
        this.credentialVersion = credentialVersion;
    }

    public long id() {
        return id;
    }

    int credentialVersion() {
        return credentialVersion;
    }
}
