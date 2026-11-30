package ru.skillfactory.shortener;

import java.io.IOException;
import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

final class FileLinkStore implements LinkStore, AutoCloseable {
    private final Path path;
    private final FileChannel lockChannel;
    private final FileLock lock;

    FileLinkStore(Path file) throws IOException {
        path = file.toAbsolutePath().normalize();
        Files.createDirectories(path.getParent());
        lockChannel = FileChannel.open(path.resolveSibling(path.getFileName() + ".lock"),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        try {
            lock = lockChannel.tryLock();
            if (lock == null) {
                throw new IOException("Хранилище уже открыто в другом экземпляре.");
            }
        } catch (OverlappingFileLockException error) {
            lockChannel.close();
            throw new IOException("Хранилище уже открыто в другом экземпляре.", error);
        } catch (IOException error) {
            lockChannel.close();
            throw error;
        }
    }

    @Override
    public Map<String, ShortLink> load() throws IOException {
        Map<String, ShortLink> links = new LinkedHashMap<>();
        if (!Files.exists(path)) {
            return links;
        }
        int lineNumber = 0;
        for (String line : Files.readAllLines(path)) {
            lineNumber++;
            try {
                String[] fields = line.split("\t", -1);
                if (fields.length != 6) {
                    throw new IllegalArgumentException("Неверное число полей");
                }
                ShortLink link = new ShortLink(LinkService.codeOf(fields[0]), UUID.fromString(fields[1]),
                        URI.create(fields[2]), Integer.parseInt(fields[3]), Integer.parseInt(fields[4]),
                        Instant.parse(fields[5]));
                if (link.limit() < 1 || link.visits() < 0 || links.putIfAbsent(link.code(), link) != null) {
                    throw new IllegalArgumentException("Неверный счётчик или повторяющийся код");
                }
            } catch (IllegalArgumentException | java.time.DateTimeException error) {
                throw new IOException("Повреждён файл ссылок, строка " + lineNumber + ".", error);
            }
        }
        return links;
    }

    @Override
    public void save(Collection<ShortLink> links) throws IOException {
        Path temporary = Files.createTempFile(path.getParent(), ".shortener-", ".tmp");
        try {
            try (var writer = Files.newBufferedWriter(temporary)) {
                for (ShortLink link : links) {
                    writer.write(String.join("\t", link.code(), link.owner().toString(),
                            link.target().toASCIIString(), Integer.toString(link.limit()),
                            Integer.toString(link.visits()), link.expiresAt().toString()));
                    writer.newLine();
                }
            }
            try {
                Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException error) {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    @Override
    public void close() throws IOException {
        try (lockChannel) {
            lock.release();
        }
    }
}
