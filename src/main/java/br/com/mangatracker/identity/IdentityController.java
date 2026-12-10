package br.com.mangatracker.identity;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
class IdentityController {
    private final Accounts accounts;
    private final AuthenticationManager authentication;
    private final HttpSessionSecurityContextRepository contexts;
    private final SessionAuthenticationStrategy sessions;
    private final BetaActivity betaActivity;

    IdentityController(Accounts accounts, AuthenticationManager authentication,
                       HttpSessionSecurityContextRepository contexts, SessionAuthenticationStrategy sessions,
                       BetaActivity betaActivity) {
        this.accounts = accounts;
        this.authentication = authentication;
        this.contexts = contexts;
        this.sessions = sessions;
        this.betaActivity = betaActivity;
    }

    @GetMapping("/api/auth/csrf")
    CsrfToken csrf(CsrfToken token) {
        return token;
    }

    @PostMapping("/api/auth/invite/accept")
    @ResponseStatus(HttpStatus.CREATED)
    Accounts.Profile accept(@RequestBody Acceptance body) {
        try {
            return accounts.accept(body.token(), body.login(), body.password());
        } catch (Accounts.InvalidInvitation ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid invitation or account details");
        }
    }

    @PostMapping("/api/admin/invitations")
    @ResponseStatus(HttpStatus.CREATED)
    Accounts.Invite issue() {
        return accounts.issue();
    }

    @PostMapping("/api/auth/login")
    Accounts.Profile login(@RequestBody Login body, HttpServletRequest request, HttpServletResponse response) {
        String login = Accounts.normalize(body.login());
        if (login.length() > 100 || !Accounts.validPassword(body.password())) {
            throw invalidCredentials();
        }
        try {
            var auth = authentication.authenticate(UsernamePasswordAuthenticationToken.unauthenticated(login, body.password()));
            var profile = accounts.profile(((AccountPrincipal) auth.getPrincipal()).id());
            sessions.onAuthentication(auth, request, response);
            var context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(auth);
            SecurityContextHolder.setContext(context);
            contexts.saveContext(context, request, response);
            betaActivity.record(profile);
            return profile;
        } catch (AuthenticationException ex) {
            throw invalidCredentials();
        }
    }

    @GetMapping("/api/me")
    Accounts.Profile me(@AuthenticationPrincipal AccountPrincipal principal) {
        var profile = accounts.profile(principal.id());
        betaActivity.record(profile);
        return profile;
    }

    private ResponseStatusException invalidCredentials() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid credentials");
    }

    record Login(String login, String password) {
        @Override public String toString() { return "Login[redacted]"; }
    }
    record Acceptance(String token, String login, String password) {
        @Override public String toString() { return "Acceptance[redacted]"; }
    }
}
