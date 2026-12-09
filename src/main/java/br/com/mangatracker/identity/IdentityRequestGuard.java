package br.com.mangatracker.identity;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.web.filter.OncePerRequestFilter;

final class IdentityRequestGuard extends OncePerRequestFilter {
    private final Accounts accounts;
    private final int loginLimit;
    private final int searchLimit;
    private final Cache<String, AtomicInteger> counters = Caffeine.newBuilder()
            .maximumSize(4096).expireAfterWrite(Duration.ofMinutes(1)).build();

    IdentityRequestGuard(Accounts accounts, int loginLimit, int searchLimit) {
        if (loginLimit < 1 || searchLimit < 1) {
            throw new IllegalArgumentException("Identity request limits must be positive");
        }
        this.accounts = accounts;
        this.loginLimit = loginLimit;
        this.searchLimit = searchLimit;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        AccountPrincipal principal = auth != null && auth.getPrincipal() instanceof AccountPrincipal account ? account : null;
        if (principal != null && !accounts.sessionIsCurrent(principal)) {
            new SecurityContextLogoutHandler().logout(request, response, auth);
            response.sendError(401);
            return;
        }
        String path = request.getRequestURI().substring(request.getContextPath().length());
        if (("POST".equals(request.getMethod()) && "/api/auth/login".equals(path)
                && exceeds("login:" + request.getRemoteAddr(), loginLimit))
                || ("GET".equals(request.getMethod()) && principal != null && isSearch(path)
                && exceeds("search:" + principal.id(), searchLimit))) {
            response.setHeader("Retry-After", "60");
            response.sendError(429);
            return;
        }
        chain.doFilter(request, response);
    }

    private boolean exceeds(String key, int limit) {
        return counters.get(key, ignored -> new AtomicInteger()).incrementAndGet() > limit;
    }

    private static boolean isSearch(String path) {
        return path.equals("/api/catalog/search")
                || (path.startsWith("/api/providers/") && path.endsWith("/manga"));
    }
}
