package dev.denismasterherobrine.argentum.launch.fml;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import net.neoforged.fml.loading.FMLPaths;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// Remembers which file of FML's own folder of extracted jars holds which nested jar.
final class ExtractedJars {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/discovery");
    private static final String HEADER = "argentum nested jars 1";

    private record Content(long crc, long size, String name) {}

    private final Path index = FMLPaths.GAMEDIR.get().resolve(".argentum").resolve("nested-jars.txt");
    private final Path folder = FMLPaths.JIJ_CACHEDIR.get();
    private final Map<Content, String> hashes = new ConcurrentHashMap<>();
    private volatile boolean changed;

    void load() {
        if (!Files.isRegularFile(index)) {
            return;
        }
        try {
            List<String> lines = Files.readAllLines(index, StandardCharsets.UTF_8);
            if (lines.isEmpty() || !lines.getFirst().equals(HEADER)) {
                return;
            }
            for (String line : lines.subList(1, lines.size())) {
                String[] parts = line.split(" ", 4);
                if (parts.length == 4 && parts[0].length() == 64) {
                    hashes.put(new Content(Long.parseLong(parts[1], 16), Long.parseLong(parts[2]), parts[3]), parts[0]);
                }
            }
        } catch (IOException | RuntimeException e) {
            LOG.debug("Could not read {}", index, e);
            hashes.clear();
        }
    }

    void save() {
        if (!changed) {
            return;
        }
        List<String> lines = new ArrayList<>();
        lines.add(HEADER);
        hashes.forEach((content, hash) -> {
            if (Files.isRegularFile(folder.resolve(hash).resolve(content.name()))) {
                lines.add(hash + " " + Long.toHexString(content.crc()) + " " + content.size() + " " + content.name());
            }
        });
        try {
            Files.createDirectories(index.getParent());
            Path tmp = index.resolveSibling(index.getFileName() + ".tmp");
            Files.write(tmp, lines, StandardCharsets.UTF_8);
            Files.move(tmp, index, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            LOG.debug("Could not write {}", index, e);
        }
    }

    Path fileFor(ZipFile zip, ZipEntry entry) throws IOException {
        String name = entry.getName().substring(entry.getName().lastIndexOf('/') + 1);
        Content content = new Content(entry.getCrc(), entry.getSize(), name);
        String known = hashes.get(content);
        if (known != null) {
            Path file = folder.resolve(known).resolve(name);
            if (Files.isRegularFile(file) && Files.size(file) == entry.getSize()) {
                return file;
            }
        }
        Path tmp = Files.createTempFile(folder, "_argentum", ".tmp");
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream in = zip.getInputStream(entry); OutputStream out = new DigestOutputStream(Files.newOutputStream(tmp), digest)) {
                in.transferTo(out);
            }
            String hash = HexFormat.of().formatHex(digest.digest());
            Path file = folder.resolve(hash).resolve(name);
            if (!Files.isRegularFile(file) || Files.size(file) != entry.getSize()) {
                Files.createDirectories(file.getParent());
                try {
                    Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
                }
            }
            hashes.put(content, hash);
            changed = true;
            return file;
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}
