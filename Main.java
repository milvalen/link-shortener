import java.awt.Desktop;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

class Main {
    private static final Duration LIFETIME = Duration.ofDays(1);
    private static final String PREFIX = "short.local/";
    private static final Path STORE = Path.of("links.properties");
    private static final Properties data = new Properties();
    private static UUID owner;

    public static void main(String[] args) {
        try {
            if (Files.exists(STORE)) {
                try (var input = Files.newBufferedReader(STORE)) {
                    data.load(input);
                }
            }
            var cleanup = Executors.newSingleThreadScheduledExecutor();
            try {
                cleanup.scheduleWithFixedDelay(Main::cleanExpiredLinks, 1, 1, TimeUnit.SECONDS);
                run();
            } finally {
                cleanup.shutdown();
            }
        } catch (IOException e) {
            System.err.println("Storage error: %s".formatted(e.getMessage()));
        }
    }

    private static void run() throws IOException {
        System.out.println("new <url> <limit> | login <uuid> | list | limit <code> <limit> | delete <code> | open <short-link> | quit");
        try (var reader = new BufferedReader(new InputStreamReader(System.in))) {
            while (true) {
                showNotices();
                System.out.print("> ");
                var input = reader.readLine();
                if (input == null) {
                    return;
                }
                var line = input.strip();
                if (line.equals("quit")) {
                    return;
                }
                try {
                    execute(line);
                } catch (IllegalArgumentException | IllegalStateException e) {
                    System.out.println(e.getMessage());
                }
            }
        }
    }

    private static synchronized void showNotices() throws IOException {
        expire();
        if (owner != null && data.containsKey("notice." + owner)) {
            System.out.print(data.remove("notice." + owner));
            save();
        }
    }

    private static synchronized void cleanExpiredLinks() {
        try {
            expire();
        } catch (IOException e) {
            System.err.println("Storage error: %s".formatted(e.getMessage()));
        }
    }

    private static synchronized void execute(String line) throws IOException {
        expire();
        var parts = line.split("\\s+");
        switch (parts[0]) {
            case "new" -> {
                requireArgs(parts, 3);
                create(parts[1], positiveLimit(parts[2]));
            }
            case "login" -> {
                requireArgs(parts, 2);
                var id = UUID.fromString(parts[1]);
                if (!data.containsKey("user." + id)) {
                    throw new IllegalArgumentException("Unknown UUID");
                }
                owner = id;
            }
            case "list" -> {
                requireArgs(parts, 1);
                requireOwner();
                for (var key : data.stringPropertyNames().stream().sorted().toList()) {
                    if (key.startsWith("link.")) {
                        var link = getLink(key.substring(5));
                        if (link.owner().equals(owner)) {
                            System.out.println("%s%s %s %d/%d expires %s".formatted(
                                    PREFIX, key.substring(5), link.url(), link.visits(), link.limit(), link.expires()));
                        }
                    }
                }
            }
            case "limit" -> {
                requireArgs(parts, 3);
                var code = code(parts[1]);
                var link = ownedLink(code);
                var limit = positiveLimit(parts[2]);
                putLink(code, new Link(link.owner(), link.url(), link.expires(), link.visits(), limit));
                if (link.visits() >= limit && link.visits() < link.limit()) {
                    notifyOwner(link, code, "visit limit reached");
                }
                save();
            }
            case "delete" -> {
                requireArgs(parts, 2);
                var code = code(parts[1]);
                ownedLink(code);
                data.remove("link." + code);
                save();
            }
            case "open" -> {
                requireArgs(parts, 2);
                open(code(parts[1]));
            }
            default -> {
                if (parts.length == 1 && line.startsWith(PREFIX)) {
                    open(code(line));
                } else {
                    throw new IllegalArgumentException("Unknown command");
                }
            }
        }
    }

    private static void create(String input, int limit) throws IOException {
        var url = URI.create(input);
        var scheme = url.getScheme();
        if (url.getHost() == null || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
            throw new IllegalArgumentException("Enter an absolute HTTP or HTTPS URL");
        }
        if (owner == null) {
            owner = UUID.randomUUID();
            data.setProperty("user." + owner, "");
            System.out.println("Save your UUID: %s".formatted(owner));
        }
        String code;
        do {
            code = UUID.randomUUID().toString().substring(0, 8);
        } while (data.containsKey("link." + code) || data.containsKey("expired." + code));
        putLink(code, new Link(owner, url, Instant.now().plus(LIFETIME), 0, limit));
        save();

        System.out.println("%s%s".formatted(PREFIX, code));
    }

    private static void open(String code) throws IOException {
        var link = getLink(code);
        if (link.visits() >= link.limit()) {
            throw new IllegalStateException("Link unavailable: visit limit reached");
        }
        try {
            if (!Desktop.isDesktopSupported()) {
                System.out.println("Browser opening is unavailable on this system");
                return;
            }
            var desktop = Desktop.getDesktop();
            if (!desktop.isSupported(Desktop.Action.BROWSE)) {
                System.out.println("Browser opening is unavailable on this system");
                return;
            }
            desktop.browse(link.url());
        } catch (IOException e) {
            System.out.println("Could not open browser: %s".formatted(e.getMessage()));
            return;
        }
        var visits = link.visits() + 1;
        putLink(code, new Link(link.owner(), link.url(), link.expires(), visits, link.limit()));
        if (visits == link.limit()) {
            notifyOwner(link, code, "visit limit reached");
        }
        save();
    }

    private static void expire() throws IOException {
        var now = Instant.now();
        var changed = false;
        for (var key : data.stringPropertyNames()) {
            if (key.startsWith("link.")) {
                var code = key.substring(5);
                var link = getLink(code);
                if (!link.expires().isAfter(now)) {
                    notifyOwner(link, code, "expired");
                    data.remove(key);
                    data.setProperty("expired." + code, "");
                    changed = true;
                }
            }
        }
        if (changed) {
            save();
        }
    }

    private static void notifyOwner(Link link, String code, String reason) {
        var key = "notice." + link.owner();
        data.setProperty(key, data.getProperty(key, "") + "%s%s: %s%n".formatted(PREFIX, code, reason));
    }

    private static void requireOwner() {
        if (owner == null) {
            throw new IllegalStateException("Use login <uuid> first");
        }
    }

    private static Link ownedLink(String code) {
        requireOwner();
        var link = getLink(code);
        if (!link.owner().equals(owner)) {
            throw new IllegalStateException("Only the owner can change this link");
        }

        return link;
    }

    private static Link getLink(String code) {
        var entry = data.getProperty("link." + code);
        if (entry == null) {
            throw new IllegalArgumentException(data.containsKey("expired." + code)
                    ? "Link unavailable: expired" : "Unknown short link");
        }
        var fields = entry.split("\t");

        return new Link(UUID.fromString(fields[0]), URI.create(fields[1]), Instant.parse(fields[2]),
                Integer.parseInt(fields[3]), Integer.parseInt(fields[4]));
    }

    private static void putLink(String code, Link link) {
        data.setProperty("link." + code, "%s\t%s\t%s\t%d\t%d".formatted(
                link.owner(), link.url().toASCIIString(), link.expires(), link.visits(), link.limit()));
    }

    private static void save() throws IOException {
        var temp = Path.of("links.tmp");
        try (var output = Files.newBufferedWriter(temp)) {
            data.store(output, null);
        }
        Files.move(temp, STORE, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    private static String code(String value) {
        return value.startsWith(PREFIX) ? value.substring(PREFIX.length()) : value;
    }

    private static int positiveLimit(String value) {
        var limit = Integer.parseInt(value);
        if (limit < 1) {
            throw new IllegalArgumentException("Limit must be positive");
        }

        return limit;
    }

    private static void requireArgs(String[] parts, int count) {
        if (parts.length != count) {
            throw new IllegalArgumentException("Wrong number of arguments");
        }
    }

    private record Link(UUID owner, URI url, Instant expires, int visits, int limit) {}
}
