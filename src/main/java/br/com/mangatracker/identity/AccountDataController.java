package br.com.mangatracker.identity;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.web.bind.annotation.*;

@RestController
class AccountDataController {
    private final AccountData data;
    private final Accounts accounts;
    private final String privacyContact;
    private final BetaActivity betaActivity;

    AccountDataController(AccountData data, Accounts accounts, @Value("${tracker.privacy.contact:}") String privacyContact,
                          BetaActivity betaActivity) {
        this.data = data;
        this.accounts = accounts;
        this.privacyContact = privacyContact;
        this.betaActivity = betaActivity;
    }

    @PatchMapping("/api/me")
    Accounts.Profile update(@AuthenticationPrincipal AccountPrincipal principal, @RequestBody ProfileUpdate update) {
        return data.update(principal.id(), update.displayName());
    }

    @GetMapping("/api/me/preferences")
    AccountData.Preferences preferences(@AuthenticationPrincipal AccountPrincipal principal) {
        return data.preferences(principal.id());
    }

    @PatchMapping("/api/me/preferences")
    AccountData.Preferences preferences(@AuthenticationPrincipal AccountPrincipal principal,
                                       @RequestBody AccountData.Preferences preferences) {
        return data.preferences(principal.id(), preferences.languages());
    }

    @GetMapping("/api/me/data")
    ResponseEntity<AccountData.Export> export(@AuthenticationPrincipal AccountPrincipal principal) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(data.export(principal.id()));
    }

    @DeleteMapping("/api/me/data")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@AuthenticationPrincipal AccountPrincipal principal, @RequestBody Deletion body,
                HttpServletRequest request, HttpServletResponse response, Authentication authentication) {
        data.delete(principal.id(), body.password());
        new SecurityContextLogoutHandler().logout(request, response, authentication);
    }

    @PostMapping("/api/admin/users/{id}/recovery")
    ResponseEntity<Accounts.Invite> issueRecovery(@PathVariable long id) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(accounts.issueRecovery(id));
    }

    @PostMapping("/api/auth/recover")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void recover(@RequestBody Recovery recovery) {
        accounts.recover(recovery.token(), recovery.password());
    }

    @GetMapping("/api/privacy")
    Privacy privacy() {
        var retention = new java.util.ArrayList<>(List.of("Dados da conta permanecem enquanto ela estiver ativa.",
                        "A exclusão remove os dados pessoais do banco operacional.",
                        "A limpeza diária elimina convites expirados.",
                        "A política de produção deve informar retenção e expurgo de backups antes do beta."));
        if (betaActivity.enabled()) {
            retention.add("A métrica do beta registra apenas em quais semanas a conta autenticada visitou o serviço, por até 12 semanas.");
        }
        return new Privacy("Gerenciar conta, preferências, biblioteca e progresso de leitura.",
                List.copyOf(retention),
                privacyContact.isBlank() ? null : privacyContact,
                "/api/me/data");
    }

    @ExceptionHandler({AccountData.InvalidData.class, Accounts.InvalidInvitation.class})
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    void invalid() {}

    record ProfileUpdate(String displayName) {}
    record Deletion(String password) {
        @Override public String toString() { return "Deletion[redacted]"; }
    }
    record Recovery(String token, String password) {
        @Override public String toString() { return "Recovery[redacted]"; }
    }
    record Privacy(String purpose, List<String> retention, String contact, String dataEndpoint) {}
}
