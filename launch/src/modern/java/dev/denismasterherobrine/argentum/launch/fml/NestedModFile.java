package dev.denismasterherobrine.argentum.launch.fml;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import net.neoforged.fml.loading.FMLPaths;

final class NestedModFile {
    private NestedModFile() {}

    static Path extract(Path outer, String entryName) throws IOException {
        Path dir = FMLPaths.GAMEDIR.get().resolve(".argentum").resolve("mod");
        try (ZipFile zip = new ZipFile(outer.toFile())) {
            ZipEntry entry = zip.getEntry(entryName);
            if (entry == null) {
                throw new IOException(outer + " has no " + entryName);
            }
            Path file = dir.resolve(String.format("argentum-mod-%08x.jar", entry.getCrc()));
            if (!matches(file, entry)) {
                Files.createDirectories(dir);
                Path tmp = Files.createTempFile(dir, "argentum-mod", ".tmp");
                try {
                    try (InputStream in = zip.getInputStream(entry)) {
                        Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
                    }
                    try {
                        Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                    } catch (AtomicMoveNotSupportedException e) {
                        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
                    }
                } finally {
                    Files.deleteIfExists(tmp);
                }
            }
            removeOthers(dir, file);
            return file;
        }
    }

    // The content, not only the size: a crash can leave a file of the right size full of zeros.
    private static boolean matches(Path file, ZipEntry entry) throws IOException {
        if (!Files.isRegularFile(file) || Files.size(file) != entry.getSize()) {
            return false;
        }
        CRC32 crc = new CRC32();
        crc.update(Files.readAllBytes(file));
        return crc.getValue() == entry.getCrc();
    }

    private static void removeOthers(Path dir, Path current) {
        try (DirectoryStream<Path> files = Files.newDirectoryStream(dir, "argentum-mod-*.jar")) {
            for (Path file : files) {
                if (!file.equals(current)) {
                    Files.deleteIfExists(file);
                }
            }
        } catch (IOException e) {
            // in use by another running game
        }
    }
}
