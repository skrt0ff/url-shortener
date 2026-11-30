package ru.skillfactory.shortener;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.StringReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

public final class ShortenerChecks {
    private static final String URL = "https://example.org/a-long-address";
    private static final UUID ALICE = UUID.randomUUID();
    private static final UUID BOB = UUID.randomUUID();

    private ShortenerChecks() {}

    public static void main(String[] args) throws Exception {
        test("create and open", f -> {
            ShortLink link = f.service.create(ALICE, URL, 2);
            f.service.open(link.address(), f.opened::add);
            equal(List.of(URI.create(URL)), f.opened);
            equal(1, f.service.list(ALICE).get(0).visits());
        });
        test("bare code", f -> {
            ShortLink link = f.service.create(ALICE, URL, 2);
            f.service.open(link.code(), f.opened::add);
            equal(1, f.opened.size());
        });
        test("same URL for different owners", f -> {
            ShortLink first = f.service.create(ALICE, URL, 2);
            ShortLink second = f.service.create(BOB, URL, 2);
            truth(!first.code().equals(second.code()), "Codes must differ");
            equal(List.of(first), f.service.list(ALICE));
            equal(List.of(second), f.service.list(BOB));
        });
        test("multiple links per owner", f -> {
            f.service.create(ALICE, URL, 2);
            f.service.create(ALICE, URL, 3);
            equal(2, f.service.list(ALICE).size());
        });
        test("last allowed visit and rejection", f -> {
            ShortLink link = f.service.create(ALICE, URL, 1);
            f.service.open(link.code(), f.opened::add);
            fails(IllegalArgumentException.class, () -> f.service.open(link.code(), f.opened::add));
            equal(1, f.opened.size());
            equal(1, f.events.size());
            truth(f.events.get(0).contains("лимит"), "Expected limit notification");
        });
        test("expiry at exact boundary", f -> {
            ShortLink link = f.service.create(ALICE, URL, 2);
            f.clock.advance(Duration.ofMinutes(1));
            fails(IllegalArgumentException.class, () -> f.service.open(link.code(), f.opened::add));
            equal(0, f.opened.size());
            equal(List.of(), f.service.list(ALICE));
        });
        test("automatic cleanup removes persisted link and notifies once", f -> {
            f.service.create(ALICE, URL, 2);
            f.clock.advance(Duration.ofMinutes(2));
            equal(1, f.service.removeExpired());
            equal(0, f.service.removeExpired());
            equal(0, f.store.links.size());
            equal(1, f.events.size());
            truth(f.events.get(0).contains("истёк"), "Expected expiry notification");
        });
        test("foreign owner cannot edit or delete", f -> {
            ShortLink link = f.service.create(ALICE, URL, 2);
            fails(IllegalArgumentException.class, () -> f.service.edit(BOB, link.code(), null, 3));
            fails(IllegalArgumentException.class, () -> f.service.delete(BOB, link.code()));
            equal(List.of(link), f.service.list(ALICE));
        });
        test("owner can delete", f -> {
            ShortLink link = f.service.create(ALICE, URL, 2);
            f.service.delete(ALICE, link.address());
            equal(List.of(), f.service.list(ALICE));
        });
        test("edit restores availability without resetting count or TTL", f -> {
            ShortLink link = f.service.create(ALICE, URL, 1);
            f.service.open(link.code(), f.opened::add);
            ShortLink edited = f.service.edit(ALICE, link.address(), "https://example.net", 2);
            equal(1, edited.visits());
            equal(link.expiresAt(), edited.expiresAt());
            f.service.open(link.code(), f.opened::add);
            equal(URI.create("https://example.net"), f.opened.get(1));
        });
        test("reject lower limit than visits", f -> {
            ShortLink link = f.service.create(ALICE, URL, 3);
            f.service.open(link.code(), f.opened::add);
            f.service.open(link.code(), f.opened::add);
            fails(IllegalArgumentException.class, () -> f.service.edit(ALICE, link.code(), null, 1));
        });
        test("validate URL scheme, host and credentials", f -> {
            for (String invalid : List.of("example.org", "file:///tmp/a", "https://", "https://u:p@example.org")) {
                fails(IllegalArgumentException.class, () -> f.service.create(ALICE, invalid, 2));
            }
        });
        test("validate limit boundaries and code", f -> {
            fails(IllegalArgumentException.class, () -> f.service.create(ALICE, URL, 0));
            fails(IllegalArgumentException.class, () -> f.service.create(ALICE, URL, 101));
            fails(IllegalArgumentException.class, () -> f.service.open("short://bad", f.opened::add));
        });
        test("browser failure restores remaining visits", f -> {
            ShortLink link = f.service.create(ALICE, URL, 1);
            fails(IOException.class, () -> f.service.open(link.code(), ignored -> {
                throw new IOException("Browser unavailable");
            }));
            equal(0, f.service.list(ALICE).get(0).visits());
            equal(List.of(), f.events);
            f.service.open(link.code(), f.opened::add);
            equal(1, f.opened.size());
        });
        test("storage failure leaves original state", f -> {
            ShortLink link = f.service.create(ALICE, URL, 2);
            f.store.failWrites = true;
            fails(IOException.class, () -> f.service.edit(ALICE, link.code(), null, 3));
            equal(List.of(link), f.service.list(ALICE));
        });
        test("file storage reload and process lock", f -> {
            Path file = f.directory.resolve("links.tsv");
            String code;
            try (var store = new FileLinkStore(file)) {
                var service = new LinkService(f.clock, Duration.ofMinutes(1), 100, store, f.events::add);
                code = service.create(ALICE, URL, 3).code();
                service.open(code, f.opened::add);
                fails(IOException.class, () -> {
                    try (var second = new FileLinkStore(file)) {
                        second.load();
                    }
                });
            }
            try (var reopened = new FileLinkStore(file)) {
                ShortLink fromDisk = reopened.load().get(code);
                equal(1, fromDisk.visits());
                equal(ALICE, fromDisk.owner());
                equal(URI.create(URL), fromDisk.target());
            }
        });
        test("console handles errors and shows generated owner and link", f -> {
            String output = runConsole(f, "open bad\nshorten " + URL + " 2\nlist\nexit\n");
            truth(output.contains("Ошибка:"), "Expected error message");
            truth(output.contains("Ваш UUID:"), "Expected generated owner");
            truth(output.lines().filter(line -> line.startsWith("short://")).count() == 2,
                    "Expected link on creation and in list");
        });
        test("console redirects and rejects after limit", f -> {
            ShortLink link = f.service.create(ALICE, URL, 1);
            String output = runConsole(f, "user " + ALICE + "\n" + link.address() + "\nopen "
                    + link.code() + "\nexit\n");
            equal(List.of(URI.create(URL)), f.opened);
            truth(output.contains("Переход передан браузеру."), "Expected successful redirect");
            truth(output.contains("Лимит переходов исчерпан"), "Expected blocked redirect");
        });
        test("settings read from file and based on config directory", f -> {
            Path config = f.directory.resolve("test.properties");
            Files.writeString(config, "ttl.seconds=13\ncleanup.seconds=2\nlimit.default=5\n"
                    + "limit.max=7\ndata.file=sub/links.tsv\n");
            Settings settings = Settings.load(config);
            equal(Duration.ofSeconds(13), settings.ttl());
            equal(7, settings.maxLimit());
            equal(f.directory.resolve("sub/links.tsv"), settings.dataFile());
        });
        System.out.println("Все 19 проверок пройдены.");
    }

    private static String runConsole(Fixture fixture, String input) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var output = new PrintStream(bytes, true, StandardCharsets.UTF_8)) {
            var console = new ConsoleApp(fixture.service, 2, fixture.opened::add, output);
            console.run(new BufferedReader(new StringReader(input)), false);
        }
        return bytes.toString(StandardCharsets.UTF_8);
    }

    private static void test(String name, Test scenario) throws Exception {
        Path directory = Files.createTempDirectory("shortener-check-");
        try {
            scenario.run(new Fixture(directory));
            System.out.println("OK " + name);
        } finally {
            try (var paths = Files.walk(directory)) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
                    Files.delete(path);
                }
            }
        }
    }

    private static void equal(Object expected, Object actual) {
        truth(Objects.equals(expected, actual), "Expected " + expected + ", got " + actual);
    }

    private static void truth(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void fails(Class<? extends Exception> expected, Checked action) throws Exception {
        try {
            action.run();
        } catch (Exception error) {
            if (expected.isInstance(error)) {
                return;
            }
            throw error;
        }
        throw new AssertionError("Expected " + expected.getSimpleName());
    }

    @FunctionalInterface
    private interface Test {
        void run(Fixture fixture) throws Exception;
    }

    @FunctionalInterface
    private interface Checked {
        void run() throws Exception;
    }

    private static final class Fixture {
        private final MemoryStore store = new MemoryStore();
        private final MutableClock clock = new MutableClock();
        private final List<URI> opened = new ArrayList<>();
        private final List<String> events = new ArrayList<>();
        private final Path directory;
        private final LinkService service;

        Fixture(Path directory) throws IOException {
            this.directory = directory;
            service = new LinkService(clock, Duration.ofMinutes(1), 100, store, events::add);
        }
    }

    private static final class MemoryStore implements LinkStore {
        private Map<String, ShortLink> links = new LinkedHashMap<>();
        private boolean failWrites;

        @Override
        public Map<String, ShortLink> load() {
            return Map.copyOf(links);
        }

        @Override
        public void save(Collection<ShortLink> values) throws IOException {
            if (failWrites) {
                throw new IOException("Storage is unavailable");
            }
            Map<String, ShortLink> saved = new LinkedHashMap<>();
            values.forEach(link -> saved.put(link.code(), link));
            links = saved;
        }
    }

    private static final class MutableClock extends Clock {
        private Instant current = Instant.parse("2026-11-30T12:00:00Z");

        void advance(Duration duration) {
            current = current.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(current, zone);
        }

        @Override
        public Instant instant() {
            return current;
        }
    }
}
