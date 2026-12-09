package br.com.mangatracker.feed;

import br.com.mangatracker.identity.AccountPrincipal;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
class FeedController {
    private final PersonalFeed feed;

    FeedController(PersonalFeed feed) {
        this.feed = feed;
    }

    @GetMapping("/api/me/feed")
    PersonalFeed.Page find(@AuthenticationPrincipal AccountPrincipal account,
                           @RequestParam(required = false) String language,
                           @RequestParam(defaultValue = "0") int page,
                           @RequestParam(defaultValue = "20") int size) {
        String selected = language == null ? null : language.strip().toLowerCase(Locale.ROOT);
        if (page < 0 || size < 1 || size > 100 || (long) page * size > 10_000
                || (selected != null && !selected.matches("[a-z]{2,3}(-[a-z0-9]{2,8})?"))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid feed filters");
        }
        return feed.find(account.id(), selected, page, size);
    }
}
