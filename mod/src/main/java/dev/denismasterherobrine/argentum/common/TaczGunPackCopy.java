package dev.denismasterherobrine.argentum.common;

import com.mojang.logging.LogUtils;
import dev.denismasterherobrine.argentum.LaunchBridge;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ForkJoinTask;
import java.util.stream.Stream;
import net.neoforged.fml.loading.FMLPaths;
import org.slf4j.Logger;

public final class TaczGunPackCopy {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String FORMAT = "argentum-tacz-copy 1";

    private TaczGunPackCopy() {}

    public static boolean enabled() {
        return LaunchBridge.feature("skip_noop_mod_work", true);
    }

    public static boolean unchanged(URI source, Path destination) {
        if (!enabled()) {
            return false;
        }
        long start = System.nanoTime();
        try {
            Path record = recordFile(destination);
            if (!Files.isRegularFile(record) || !Files.isDirectory(destination)) {
                return false;
            }
            String expected = withoutNumber(Files.readString(record, StandardCharsets.UTF_8));
            ForkJoinTask<String> ahead = AHEAD.remove(key(withoutNumber(source.toString()), destination));
            String actual = ahead != null ? ahead.join() : fingerprint(source, destination);
            if (actual == null || !actual.equals(expected)) {
                return false;
            }
            LaunchBridge.mark(String.format(Locale.ROOT, "compat.tacz.gun_pack_copy skipped (%s unchanged since TACZ's last copy, checked in %d ms)",
                    destination.getFileName(), (System.nanoTime() - start) / 1_000_000L));
            return true;
        } catch (Throwable t) {
            LOGGER.debug("Could not compare TACZ's gun pack folder {} with its last copy; TACZ copies it as usual", destination, t);
            return false;
        }
    }

    public static void remember(URI source, Path destination) {
        if (!enabled()) {
            return;
        }
        Path record = null;
        try {
            record = recordFile(destination);
            String fingerprint = fingerprint(source, destination);
            if (fingerprint == null) {
                Files.deleteIfExists(record);
                return;
            }
            Files.createDirectories(record.getParent());
            Path tmp = record.resolveSibling(record.getFileName() + ".tmp");
            Files.writeString(tmp, fingerprint, StandardCharsets.UTF_8);
            Files.move(tmp, record, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (Throwable t) {
            LOGGER.debug("Could not record TACZ's gun pack copy into {}", destination, t);
            try {
                if (record != null) {
                    Files.deleteIfExists(record);
                }
            } catch (IOException ignored) {
                // nothing recorded: TACZ copies again next time
            }
        }
    }

    private static final Map<String, ForkJoinTask<String>> AHEAD = new ConcurrentHashMap<>();

    private static String key(String source, Path destination) {
        return source + "|" + destination.toAbsolutePath().normalize();
    }

    private static String withoutNumber(String text) {
        return text.replaceFirst("%23\\d+!", "!");
    }

    public static void start() {
        if (!enabled() || !OtherMods.loaded("tacz")) {
            return;
        }
        Path compat = FMLPaths.GAMEDIR.get().resolve(".argentum").resolve("compat");
        Path tacz = FMLPaths.GAMEDIR.get().resolve("tacz");
        ParallelWork.pool().execute(() -> {
            try (Stream<Path> records = Files.list(compat)) {
                for (Path record : (Iterable<Path>) records::iterator) {
                    String name = record.getFileName().toString();
                    if (!name.startsWith("tacz-") || !name.endsWith(".txt")) {
                        continue;
                    }
                    Path destination = tacz.resolve(name.substring(name.indexOf('-', 5) + 1, name.length() - 4));
                    if (!recordFile(destination).equals(record) || !Files.isDirectory(destination)) {
                        continue;
                    }
                    String source;
                    try (java.io.BufferedReader reader = Files.newBufferedReader(record, StandardCharsets.UTF_8)) {
                        reader.readLine();
                        source = withoutNumber(String.valueOf(reader.readLine()));
                    }
                    Path root = sourceRoot(source);
                    if (root != null) {
                        AHEAD.put(key(source, destination), ParallelWork.pool().submit(() -> fingerprint(source, root, destination)));
                    }
                }
            } catch (IOException | RuntimeException e) {
                LOGGER.debug("TACZ's gun pack folders are compared when it asks", e);
            }
        });
    }

    private static Path sourceRoot(String source) {
        int inside = source.indexOf("!/");
        net.neoforged.fml.loading.moddiscovery.ModFileInfo mod = net.neoforged.fml.loading.LoadingModList.get().getModFileById("tacz");
        if (inside < 0 || mod == null) {
            return null;
        }
        Path root = mod.getFile().findResource(source.substring(inside + 2));
        return Files.isDirectory(root) && withoutNumber(root.toUri().toString()).equals(source) ? root : null;
    }

    private static Path recordFile(Path destination) {
        String key = destination.toAbsolutePath().normalize().toString();
        return FMLPaths.GAMEDIR.get().resolve(".argentum").resolve("compat")
                .resolve("tacz-" + Integer.toHexString(key.hashCode()) + "-" + destination.getFileName() + ".txt");
    }

    private static String fingerprint(URI source, Path destination) throws Exception {
        return fingerprint(withoutNumber(source.toString()), Paths.get(source), destination);
    }

    private static String fingerprint(String source, Path sourceRoot, Path destination) throws IOException {
        StringBuilder sb = new StringBuilder(64 * 1024);
        sb.append(FORMAT).append('\n').append(source).append('\n');
        String jar = jarIdentity(sourceRoot.getFileSystem());
        if (jar == null) {
            return null;
        }
        sb.append(jar).append('\n');
        List<String> sourceFiles = list(sourceRoot, false);
        List<String> destinationFiles = list(destination, true);
        for (String line : sourceFiles) {
            sb.append("S ").append(line).append('\n');
        }
        for (String line : destinationFiles) {
            sb.append("D ").append(line).append('\n');
        }
        java.util.Set<String> present = new java.util.HashSet<>(destinationFiles.size() * 2);
        for (String line : destinationFiles) {
            present.add(line.substring(0, line.lastIndexOf(' ')));
        }
        for (String line : sourceFiles) {
            if (!present.contains(line)) {
                return null;
            }
        }
        return sb.toString();
    }

    private static List<String> list(Path root, boolean times) throws IOException {
        List<String> out = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : (Iterable<Path>) walk::iterator) {
                BasicFileAttributes attrs = Files.readAttributes(p, BasicFileAttributes.class);
                if (!attrs.isRegularFile()) {
                    continue;
                }
                String rel = root.relativize(p).toString().replace('\\', '/');
                out.add(times ? rel + " " + attrs.size() + " " + attrs.lastModifiedTime().toMillis() : rel + " " + attrs.size());
            }
        }
        out.sort(null);
        return out;
    }

    private static String jarIdentity(FileSystem fs) {
        if (fs == FileSystems.getDefault()) {
            return null;
        }
        try {
            Object primary = fs.getClass().getMethod("getPrimaryPath").invoke(fs);
            if (primary instanceof Path jar && jar.getFileSystem() == FileSystems.getDefault() && Files.isRegularFile(jar)) {
                BasicFileAttributes attrs = Files.readAttributes(jar, BasicFileAttributes.class);
                return "jar " + jar.toAbsolutePath().normalize() + " " + attrs.size() + " " + attrs.lastModifiedTime().toMillis();
            }
        } catch (ReflectiveOperationException | IOException | RuntimeException e) {
            LOGGER.debug("Could not identify the jar behind {}", fs, e);
        }
        return null;
    }
}
