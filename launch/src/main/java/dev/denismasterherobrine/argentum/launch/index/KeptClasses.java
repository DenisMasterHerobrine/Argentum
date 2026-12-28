package dev.denismasterherobrine.argentum.launch.index;

import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.loader.LoaderBackend;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// What the class indexes need to know of each jar, kept from launch to launch: on Fabric and Forge. A changed jar is looked at again, the others are not.
public final class KeptClasses {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/index");
    private static final int MAGIC = 0x41524B32;
    private static final String[] NONE = new String[0];

    public static final int ONLY_IN = 1;
    public static final int OBJECT_HOLDER = 2;
    public static final int SUBSCRIBER = 4;

    // supers: the superclass first, then the interfaces; empty for a class without a superclass.
    public record Entry(String name, String[] supers, int flags) {
        public static Entry of(String name, String superName, String[] interfaces, int flags) {
            if (superName == null) {
                return new Entry(name, NONE, flags);
            }
            String[] supers = new String[interfaces.length + 1];
            supers[0] = superName;
            System.arraycopy(interfaces, 0, supers, 1, interfaces.length);
            return new Entry(name, supers, flags);
        }
    }

    // identity: the same for the same content at the same place; 0 if the jar cannot be told apart.
    public record Jar(long identity, List<Entry> classes) {}

    private KeptClasses() {}

    private static Path file() {
        return LoaderBackend.get().gameDir().resolve(".argentum").resolve("scan").resolve("hierarchy.bin");
    }

    public static boolean enabled() {
        return LaunchConfig.get().feature("scan_cache");
    }

    public static long mix(long h, long v) {
        h ^= v + 0x9E3779B97F4A7C15L + (h << 6) + (h >>> 2);
        return h * 0xBF58476D1CE4E5B9L;
    }

    public static int index(Jar jar) {
        Map<String, Set<String>> packages = new HashMap<>();
        for (Entry c : jar.classes()) {
            int slash = c.name().lastIndexOf('/');
            if (slash > 0) {
                Set<String> onlyIn = packages.computeIfAbsent(c.name().substring(0, slash), p -> new HashSet<>());
                if ((c.flags() & ONLY_IN) != 0) {
                    onlyIn.add(c.name());
                }
            }
        }
        packages.forEach(ClassIndex::addPackage);
        if (jar.identity() != 0) {
            ClassIndex.addJar(jar.identity());
            packages.keySet().forEach(p -> ClassIndex.addPackageJar(p, jar.identity()));
        }
        // Last: whoever finds a class there relies on the other indexes having it.
        for (Entry c : jar.classes()) {
            String[] supers = c.supers();
            Set<String> interfaces = new HashSet<>();
            for (int i = 1; i < supers.length; i++) {
                interfaces.add(supers[i]);
            }
            ClassHierarchy.add(c.name(), supers.length == 0 ? null : supers[0], interfaces);
        }
        return jar.classes().size();
    }

    public static Map<Long, Jar> load() {
        Path file = file();
        if (!enabled() || !Files.isRegularFile(file)) {
            return Map.of();
        }
        Map<Long, Jar> jars = new HashMap<>();
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file), 1 << 16))) {
            if (in.readInt() != MAGIC) {
                return Map.of();
            }
            for (int n = in.readInt(); n > 0; n--) {
                long identity = in.readLong();
                int count = in.readInt();
                List<Entry> classes = new ArrayList<>(count);
                for (int i = 0; i < count; i++) {
                    String name = in.readUTF();
                    int flags = in.readUnsignedByte();
                    int supers = in.readUnsignedShort();
                    String[] names = supers == 0 ? NONE : new String[supers];
                    for (int s = 0; s < supers; s++) {
                        names[s] = in.readUTF();
                    }
                    classes.add(new Entry(name, names, flags));
                }
                jars.put(identity, new Jar(identity, classes));
            }
            return jars;
        } catch (IOException | RuntimeException e) {
            LOG.debug("The kept class index is unreadable; the jars are looked at again", e);
            return Map.of();
        }
    }

    // Only the jars of this launch: one that is gone needs no entry.
    public static void save(List<Jar> jars) {
        Path file = file();
        try {
            Files.createDirectories(file.getParent());
            Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
            List<Jar> named = jars.stream().filter(jar -> jar.identity() != 0).toList();
            try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(temporary), 1 << 16))) {
                out.writeInt(MAGIC);
                out.writeInt(named.size());
                for (Jar jar : named) {
                    out.writeLong(jar.identity());
                    out.writeInt(jar.classes().size());
                    for (Entry c : jar.classes()) {
                        out.writeUTF(c.name());
                        out.writeByte(c.flags());
                        out.writeShort(c.supers().length);
                        for (String s : c.supers()) {
                            out.writeUTF(s);
                        }
                    }
                }
            }
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            LOG.debug("Could not keep the class index", e);
        }
    }
}
