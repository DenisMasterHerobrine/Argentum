package dev.denismasterherobrine.argentum.client.compat;

import com.mojang.logging.LogUtils;
import dev.denismasterherobrine.argentum.LaunchBridge;
import dev.denismasterherobrine.argentum.common.ParallelWork;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public final class JourneyMapFiles {
    private JourneyMapFiles() {}

    private record Wanted(ZipEntry entry, File target) {}

    public static boolean upToDate(String zipFilePath, String entryPrefix, File destination) {
        long start = System.nanoTime();
        try {
            String jar = URLDecoder.decode(zipFilePath, StandardCharsets.UTF_8).replace("file://", "");
            String prefix = entryPrefix.startsWith("/") ? entryPrefix.substring(1) : entryPrefix;
            try (ZipFile zip = new ZipFile(jar)) {
                List<Wanted> wanted = new ArrayList<>();
                for (ZipEntry entry : zip.stream().map(e -> (ZipEntry) e).toList()) {
                    if (entry.isDirectory() || !entry.getName().startsWith(prefix)) {
                        continue;
                    }
                    String relative = entry.getName().substring(prefix.length());
                    while (relative.startsWith("/") || relative.startsWith("\\")) {
                        relative = relative.substring(1);
                    }
                    if (relative.isEmpty()) {
                        continue;
                    }
                    if (relative.contains("..") || relative.indexOf('\\') >= 0 || relative.indexOf(':') >= 0) {
                        return false;
                    }
                    wanted.add(new Wanted(entry, new File(destination, relative)));
                }
                if (wanted.isEmpty()) {
                    return false;
                }
                boolean same = ParallelWork.pool().submit(() -> wanted.parallelStream().allMatch(w -> same(zip, w))).join();
                if (same) {
                    LaunchBridge.mark(String.format(Locale.ROOT, "compat.journeymap.theme_files unchanged (%s, %d files, %d ms)",
                            destination.getName(), wanted.size(), (System.nanoTime() - start) / 1_000_000L));
                }
                return same;
            }
        } catch (Throwable t) {
            LogUtils.getLogger().debug("JourneyMap's theme files in {} could not be compared; it copies them as usual", destination, t);
            return false;
        }
    }

    private static boolean same(ZipFile zip, Wanted w) {
        try {
            long size = w.entry().getSize();
            if (size < 0 || !w.target().isFile() || w.target().length() != size) {
                return false;
            }
            byte[] content;
            try (InputStream in = zip.getInputStream(w.entry())) {
                content = in.readAllBytes();
            }
            return Arrays.equals(content, Files.readAllBytes(w.target().toPath()));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
