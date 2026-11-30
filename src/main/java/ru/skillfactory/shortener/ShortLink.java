package ru.skillfactory.shortener;

import java.net.URI;
import java.time.Instant;
import java.util.UUID;

record ShortLink(String code, UUID owner, URI target, int limit, int visits, Instant expiresAt) {
    String address() {
        return "short://" + code;
    }

    boolean blocked() {
        return visits >= limit;
    }

    ShortLink withVisit() {
        return new ShortLink(code, owner, target, limit, visits + 1, expiresAt);
    }

    ShortLink edited(URI newTarget, int newLimit) {
        return new ShortLink(code, owner, newTarget, newLimit, visits, expiresAt);
    }
}
