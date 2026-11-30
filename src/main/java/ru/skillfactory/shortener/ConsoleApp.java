package ru.skillfactory.shortener;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintStream;
import java.util.UUID;

final class ConsoleApp {
    private final LinkService service;
    private final int defaultLimit;
    private final LinkService.Browser browser;
    private final PrintStream output;
    private UUID owner;

    ConsoleApp(LinkService service, int defaultLimit, LinkService.Browser browser, PrintStream output) {
        this.service = service;
        this.defaultLimit = defaultLimit;
        this.browser = browser;
        this.output = output;
    }

    void run(BufferedReader input, boolean interactive) throws IOException {
        output.println("Сервис коротких ссылок. Введите help для списка команд.");
        while (true) {
            if (interactive) {
                output.print("> ");
                output.flush();
            }
            String line = input.readLine();
            if (line == null || line.strip().equals("exit")) {
                return;
            }
            if (!line.isBlank()) {
                try {
                    execute(line.strip());
                } catch (IllegalArgumentException | IOException error) {
                    output.println("Ошибка: " + error.getMessage());
                }
            }
        }
    }

    private void execute(String line) throws IOException {
        String[] args = line.split("\\s+");
        switch (args[0]) {
            case "help" -> help();
            case "new-user" -> {
                requireLength(args, 1, 1, "new-user");
                owner = null;
                output.println("Следующая команда shorten создаст нового пользователя.");
            }
            case "user" -> changeUser(args);
            case "shorten" -> shorten(args);
            case "list" -> {
                requireLength(args, 1, 1, "list");
                var ownLinks = service.list(currentOwner());
                if (ownLinks.isEmpty()) {
                    output.println("У вас пока нет ссылок.");
                }
                ownLinks.forEach(this::printLink);
            }
            case "open" -> {
                requireLength(args, 2, 2, "open <ссылка>");
                open(args[1]);
            }
            case "limit" -> {
                requireLength(args, 3, 3, "limit <ссылка> <лимит>");
                printLink(service.edit(currentOwner(), args[1], null, parseLimit(args[2])));
            }
            case "target" -> {
                requireLength(args, 3, 3, "target <ссылка> <URL>");
                printLink(service.edit(currentOwner(), args[1], args[2], null));
            }
            case "delete" -> {
                requireLength(args, 2, 2, "delete <ссылка>");
                service.delete(currentOwner(), args[1]);
                output.println("Ссылка удалена.");
            }
            default -> {
                if (args.length == 1 && (line.startsWith("short://") || line.matches("[A-Za-z0-9_-]{8}"))) {
                    open(line);
                } else {
                    throw new IllegalArgumentException("Неизвестная команда. Введите help.");
                }
            }
        }
    }

    private void shorten(String[] args) throws IOException {
        requireLength(args, 2, 3, "shorten <URL> [лимит]");
        UUID active = owner == null ? UUID.randomUUID() : owner;
        int limit = args.length == 3 ? parseLimit(args[2]) : defaultLimit;
        ShortLink link = service.create(active, args[1], limit);
        if (owner == null) {
            owner = active;
            output.println("Ваш UUID: " + owner + ". Сохраните его для следующего входа.");
        }
        printLink(link);
    }

    private void open(String address) throws IOException {
        service.open(address, browser);
        output.println("Переход передан браузеру.");
    }

    private void changeUser(String[] args) {
        requireLength(args, 2, 2, "user <UUID>");
        UUID parsed = UUID.fromString(args[1]);
        if (!parsed.toString().equalsIgnoreCase(args[1])) {
            throw new IllegalArgumentException("Укажите UUID целиком.");
        }
        owner = parsed;
        output.println("Активный пользователь: " + owner);
    }

    private UUID currentOwner() {
        if (owner == null) {
            throw new IllegalArgumentException("Сначала создайте ссылку или укажите свой UUID командой user.");
        }
        return owner;
    }

    private void printLink(ShortLink link) {
        output.printf("%s → %s | переходы %d/%d | до %s UTC | %s%n",
                link.address(), link.target(), link.visits(), link.limit(),
                link.expiresAt().toString().replace("Z", ""), link.blocked() ? "заблокирована" : "действует");
    }

    private static int parseLimit(String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException("Лимит должен быть целым числом.");
        }
    }

    private static void requireLength(String[] args, int min, int max, String usage) {
        if (args.length < min || args.length > max) {
            throw new IllegalArgumentException("Использование: " + usage);
        }
    }

    private void help() {
        output.println("""
                shorten <URL> [лимит]      Создать ссылку. Пример: shorten https://example.org 2
                open <ссылка>              Открыть в браузере. Можно просто ввести короткую ссылку.
                user <UUID>                Выбрать пользователя. UUID выдаётся при первой ссылке.
                new-user                   Сбросить текущего пользователя перед созданием нового.
                list                       Показать свои ссылки, лимиты и сроки.
                limit <ссылка> <лимит>     Изменить максимальное число переходов.
                target <ссылка> <URL>      Изменить исходный адрес.
                delete <ссылка>            Удалить свою ссылку.
                help                       Показать команды.
                exit                       Выйти.
                """);
    }
}
