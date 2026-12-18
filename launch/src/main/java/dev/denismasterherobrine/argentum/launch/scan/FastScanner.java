package dev.denismasterherobrine.argentum.launch.scan;

import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import net.neoforged.fml.loading.modscan.ModClassVisitor;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.objectweb.asm.ClassReader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class FastScanner {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/scan");

    private FastScanner() {}

    public static int scan(Path jar, ModFileScanData result) throws IOException {
        int count = 0;
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory() || !entry.getName().endsWith(".class")) {
                    continue;
                }
                try (InputStream in = zip.getInputStream(entry)) {
                    ModClassVisitor visitor = new ModClassVisitor();
                    new ClassReader(in.readAllBytes()).accept(visitor, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG);
                    visitor.buildData(result.getClasses(), result.getAnnotations());
                    count++;
                } catch (IOException | IllegalArgumentException | ArrayIndexOutOfBoundsException e) {
                    LOG.error("Exception scanning {} entry {}", jar, entry.getName(), e);
                }
            }
        }
        StartupTimeline.SCAN_FAST_CLASSES.addAndGet(count);
        return count;
    }
}
