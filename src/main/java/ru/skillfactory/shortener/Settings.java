package ru.skillfactory.shortener;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Properties;

record Settings(Duration ttl, Duration cleanupInterval, int defaultLimit, int maxLimit, Path dataFile) {
    static Settings load(Path config) throws IOException {
        Path absolute = config.toAbsolutePath().normalize();
        Properties properties = new Properties();
        try (var input = Files.newBufferedReader(absolute)) {
            properties.load(input);
        }

        int maximum = positive(properties, "limit.max");
        int defaultLimit = positive(properties, "limit.default");
        if (defaultLimit > maximum) {
            throw new IllegalArgumentException("limit.default не может превышать limit.max.");
        }
        Path dataFile = absolute.getParent().resolve(required(properties, "data.file")).normalize();
        return new Settings(
                Duration.ofSeconds(positive(properties, "ttl.seconds")),
                Duration.ofSeconds(positive(properties, "cleanup.seconds")),
                defaultLimit, maximum, dataFile);
    }

    private static int positive(Properties properties, String key) {
        try {
            int value = Integer.parseInt(required(properties, key));
            if (value > 0) {
                return value;
            }
        } catch (NumberFormatException ignored) {
            // Report the key instead of the low-level parsing error.
        }
        throw new IllegalArgumentException("Параметр " + key + " должен быть положительным целым числом.");
    }

    private static String required(Properties properties, String key) {
        String value = properties.getProperty(key, "").strip();
        if (value.isEmpty()) {
            throw new IllegalArgumentException("В конфигурации отсутствует " + key + ".");
        }
        return value;
    }
}
