package dev.denismasterherobrine.argentum.launch;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// The flat part of a TOML file: keys with a boolean or a number. Fabric has no TOML library. Everything else in the file stays as it is.
final class ConfigFile {
    private static final Pattern ENTRY = Pattern.compile("^\\s*(?:\"([^\"]+)\"|'([^']+)'|([A-Za-z0-9_-]+))\\s*=\\s*([^#\\s]+)\\s*(?:#.*)?$");

    private final List<String> lines;
    private boolean changed;

    private ConfigFile(List<String> lines) {
        this.lines = lines;
    }

    static ConfigFile read(Path file) throws IOException {
        List<String> lines = Files.isRegularFile(file) ? new ArrayList<>(Files.readAllLines(file, StandardCharsets.UTF_8)) : new ArrayList<>();
        // Some editors put a byte order mark before the first line.
        if (!lines.isEmpty() && lines.get(0).startsWith("\uFEFF")) {
            lines.set(0, lines.get(0).substring(1));
        }
        return new ConfigFile(lines);
    }

    // Where the first table starts: keys after it are not ours.
    private int end() {
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).stripLeading().startsWith("[")) {
                return i;
            }
        }
        return lines.size();
    }

    private int find(String key) {
        for (int i = 0, end = end(); i < end; i++) {
            if (key.equals(keyOf(lines.get(i)))) {
                return i;
            }
        }
        return -1;
    }

    private static String keyOf(String line) {
        Matcher m = ENTRY.matcher(line);
        return !m.matches() ? null : m.group(1) != null ? m.group(1) : m.group(2) != null ? m.group(2) : m.group(3);
    }

    // Null if the key is not there.
    String get(String key) {
        int at = find(key);
        if (at < 0) {
            return null;
        }
        Matcher m = ENTRY.matcher(lines.get(at));
        return m.matches() ? m.group(4) : null;
    }

    // Null if the key is not there or not a boolean.
    Boolean bool(String key) {
        String value = get(key);
        return "true".equals(value) ? Boolean.TRUE : "false".equals(value) ? Boolean.FALSE : null;
    }

    // Writes the comment above the key, in the place of the one it has.
    void set(String key, String value, String comment) {
        int at = find(key);
        String entry = key + " = " + value;
        if (at < 0) {
            int end = end();
            lines.add(end, "# " + comment);
            lines.add(end + 1, entry);
        } else {
            lines.set(at, entry);
            while (at > 0 && lines.get(at - 1).stripLeading().startsWith("#")) {
                lines.remove(--at);
            }
            lines.add(at, "# " + comment);
        }
        changed = true;
    }

    void save(Path file) throws IOException {
        if (changed) {
            Files.write(file, lines, StandardCharsets.UTF_8);
        }
    }
}
