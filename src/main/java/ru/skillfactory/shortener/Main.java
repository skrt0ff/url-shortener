package ru.skillfactory.shortener;

import java.awt.Desktop;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public final class Main {
    private Main() {}

    public static void main(String[] args) {
        try {
            if (args.length > 1) {
                throw new IllegalArgumentException("Передайте один путь к файлу настроек.");
            }
            Settings settings = Settings.load(Path.of(args.length == 0 ? "shortener.properties" : args[0]));
            run(settings);
            // Desktop.browse can leave AWT running after the console closes.
            System.exit(0);
        } catch (IOException | IllegalArgumentException error) {
            System.err.println("Ошибка запуска или чтения: " + error.getMessage());
            System.exit(1);
        }
    }

    private static void run(Settings settings) throws IOException {
        try (var store = new FileLinkStore(settings.dataFile())) {
            var service = new LinkService(Clock.systemUTC(), settings.ttl(), settings.maxLimit(), store,
                    System.out::println);
            service.removeExpired();
            var scheduler = Executors.newSingleThreadScheduledExecutor();
            long interval = settings.cleanupInterval().toSeconds();
            scheduler.scheduleWithFixedDelay(() -> {
                try {
                    service.removeExpired();
                } catch (IOException error) {
                    System.err.println("Не удалось удалить просроченные ссылки: " + error.getMessage());
                }
            }, interval, interval, TimeUnit.SECONDS);

            try {
                var console = new ConsoleApp(service, settings.defaultLimit(), Main::browse, System.out);
                console.run(new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8)),
                        System.console() != null);
            } finally {
                scheduler.shutdown();
                try {
                    while (!scheduler.awaitTermination(1, TimeUnit.SECONDS)) {
                        // Keep the storage lock until the current write finishes.
                    }
                } catch (InterruptedException error) {
                    scheduler.shutdownNow();
                    Thread.currentThread().interrupt();
                    throw new IOException("Остановка сервиса прервана.", error);
                }
            }
        }
    }

    private static void browse(URI target) throws IOException {
        if (!Desktop.isDesktopSupported() || !Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
            throw new IOException("Системный браузер недоступен. Откройте в браузере: " + target);
        }
        try {
            Desktop.getDesktop().browse(target);
        } catch (IOException | UnsupportedOperationException | SecurityException error) {
            throw new IOException("Не удалось открыть системный браузер: " + target, error);
        }
    }
}
