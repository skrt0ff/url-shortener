package ru.skillfactory.shortener;

import java.io.IOException;
import java.net.URI;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;

final class LinkService {
    @FunctionalInterface
    interface Browser {
        void open(URI target) throws IOException;
    }

    private final Clock clock;
    private final Duration ttl;
    private final int maxLimit;
    private final LinkStore store;
    private final Consumer<String> notify;
    private final SecureRandom random = new SecureRandom();
    private Map<String, ShortLink> links;

    LinkService(Clock clock, Duration ttl, int maxLimit, LinkStore store, Consumer<String> notify)
            throws IOException {
        this.clock = clock;
        this.ttl = ttl;
        this.maxLimit = maxLimit;
        this.store = store;
        this.notify = notify;
        links = new LinkedHashMap<>(store.load());
    }

    synchronized ShortLink create(UUID owner, String target, int limit) throws IOException {
        Objects.requireNonNull(owner);
        URI url = parseUrl(target);
        validateLimit(limit);
        Instant now = clock.instant();
        removeExpired(now);
        byte[] bytes = new byte[6];
        String code;
        do {
            random.nextBytes(bytes);
            code = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        } while (links.containsKey(code));
        ShortLink link = new ShortLink(code, owner, url, limit, 0, now.plus(ttl));
        put(link);
        return link;
    }

    synchronized List<ShortLink> list(UUID owner) throws IOException {
        removeExpired(clock.instant());
        return links.values().stream().filter(link -> link.owner().equals(owner)).toList();
    }

    synchronized ShortLink edit(UUID owner, String address, String target, Integer limit) throws IOException {
        ShortLink current = find(address);
        requireOwner(owner, current);
        URI url = target == null ? current.target() : parseUrl(target);
        int newLimit = limit == null ? current.limit() : limit;
        validateLimit(newLimit);
        if (limit != null && newLimit < current.visits()) {
            throw new IllegalArgumentException("Новый лимит меньше числа совершённых переходов.");
        }
        ShortLink updated = current.edited(url, newLimit);
        put(updated);
        if (!current.blocked() && updated.blocked()) {
            notifyLimit(updated);
        }
        return updated;
    }

    synchronized void delete(UUID owner, String address) throws IOException {
        ShortLink link = find(address);
        requireOwner(owner, link);
        Map<String, ShortLink> candidate = new LinkedHashMap<>(links);
        candidate.remove(link.code());
        commit(candidate);
    }

    synchronized void open(String address, Browser browser) throws IOException {
        ShortLink current = find(address);
        if (current.blocked()) {
            throw new IllegalArgumentException("Лимит переходов исчерпан. Создайте новую ссылку.");
        }
        ShortLink updated = current.withVisit();
        put(updated);
        try {
            browser.open(current.target());
        } catch (IOException | RuntimeException error) {
            try {
                put(current);
            } catch (IOException rollbackError) {
                error.addSuppressed(rollbackError);
                throw new IOException("Браузер не открылся, а последний переход не удалось отменить.", error);
            }
            throw error;
        }
        if (updated.blocked()) {
            notifyLimit(updated);
        }
    }

    synchronized int removeExpired() throws IOException {
        return removeExpired(clock.instant());
    }

    private int removeExpired(Instant now) throws IOException {
        List<ShortLink> expired = new ArrayList<>();
        for (ShortLink link : links.values()) {
            if (!now.isBefore(link.expiresAt())) {
                expired.add(link);
            }
        }
        if (!expired.isEmpty()) {
            Map<String, ShortLink> candidate = new LinkedHashMap<>(links);
            expired.forEach(link -> candidate.remove(link.code()));
            commit(candidate);
            expired.forEach(link -> notify.accept(link.address()
                    + " удалена: срок действия истёк. Создайте новую ссылку."));
        }
        return expired.size();
    }

    private ShortLink find(String address) throws IOException {
        String code = codeOf(address);
        ShortLink beforeCleanup = links.get(code);
        removeExpired(clock.instant());
        ShortLink link = links.get(code);
        if (link == null) {
            throw new IllegalArgumentException(beforeCleanup == null
                    ? "Ссылка не найдена." : "Срок действия ссылки истёк.");
        }
        return link;
    }

    private void put(ShortLink link) throws IOException {
        Map<String, ShortLink> candidate = new LinkedHashMap<>(links);
        candidate.put(link.code(), link);
        commit(candidate);
    }

    private void commit(Map<String, ShortLink> candidate) throws IOException {
        store.save(candidate.values());
        links = candidate;
    }

    private void notifyLimit(ShortLink link) {
        notify.accept(link.address() + " заблокирована: лимит переходов исчерпан. "
                + "Создайте новую ссылку или увеличьте лимит.");
    }

    private void validateLimit(int limit) {
        if (limit < 1 || limit > maxLimit) {
            throw new IllegalArgumentException("Допустимый лимит: от 1 до " + maxLimit + ".");
        }
    }

    private static void requireOwner(UUID owner, ShortLink link) {
        if (!link.owner().equals(owner)) {
            throw new IllegalArgumentException("Изменять и удалять ссылку может только владелец.");
        }
    }

    static String codeOf(String address) {
        String code = address.startsWith("short://") ? address.substring("short://".length()) : address;
        if (!code.matches("[A-Za-z0-9_-]{8}")) {
            throw new IllegalArgumentException("Укажите короткую ссылку или её восьмисимвольный код.");
        }
        return code;
    }

    static URI parseUrl(String value) {
        URI uri;
        try {
            uri = URI.create(value);
        } catch (IllegalArgumentException error) {
            throw new IllegalArgumentException("Некорректный URL.", error);
        }
        if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                || uri.getHost() == null || uri.getUserInfo() != null || uri.getPort() > 65535) {
            throw new IllegalArgumentException("Укажите полный HTTP(S)-адрес без логина и пароля.");
        }
        return uri;
    }
}
