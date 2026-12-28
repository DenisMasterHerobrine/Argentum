package dev.denismasterherobrine.argentum.common;

import com.mojang.logging.LogUtils;
import dev.denismasterherobrine.argentum.LaunchBridge;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import net.neoforged.fml.jarcontents.JarContents;
import net.neoforged.fml.jarcontents.JarFileContents;
import net.neoforged.fml.jarcontents.JarResource;
import net.neoforged.fml.jarcontents.JarResourceVisitor;

public final class JarContentsIndex {
    private static final int KEY_FOLDERS = 3;
    private static final Map<JarContents, JarContentsIndex> INDEXES = new WeakHashMap<>();

    // Names in the jar's order, by their first three folders ("assets/minecraft/models/").
    private final Map<String, List<String>> byFolder = new HashMap<>();
    private final List<String> all = new ArrayList<>();
    private final UntilIdle listed = new UntilIdle();
    private boolean usable = true;

    private JarContentsIndex() {}

    public static JarContentsIndex of(JarContents contents) {
        // Folders may change while the game runs, a jar that is open does not.
        if (!(contents instanceof JarFileContents)) {
            return null;
        }
        synchronized (contents) {
            JarContentsIndex index;
            synchronized (INDEXES) {
                index = INDEXES.get(contents);
            }
            if (index == null) {
                index = new JarContentsIndex();
                contents.visitContent("", index::add);
                synchronized (INDEXES) {
                    INDEXES.put(contents, index);
                }
                index.listed.then(() -> forget(contents));
            } else {
                index.listed.used();
            }
            return index.usable ? index : null;
        }
    }

    private static void forget(JarContents contents) {
        synchronized (INDEXES) {
            INDEXES.remove(contents);
        }
    }

    private void add(String name, JarResource resource) {
        if (!name.contains("assets/") && !name.contains("data/")) {
            return;
        }
        // A multi-release jar answers differently for one file than for all of them.
        if (name.startsWith("META-INF/versions/")) {
            this.usable = false;
            return;
        }
        this.all.add(name);
        String folder = keyOf(name);
        if (folder != null) {
            this.byFolder.computeIfAbsent(folder, f -> new ArrayList<>()).add(name);
        }
    }

    private static String keyOf(String name) {
        int end = 0;
        for (int i = 0; i < KEY_FOLDERS; i++) {
            end = name.indexOf('/', end) + 1;
            if (end == 0) {
                return null;
            }
        }
        return name.substring(0, end);
    }

    private static boolean plain(String folder) {
        return folder.endsWith("/") && !folder.startsWith("/") && !folder.contains("//") && folder.indexOf('\\') < 0
                && (folder.contains("assets/") || folder.contains("data/"));
    }

    // Names under a folder, or null when the index cannot tell.
    public List<String> under(String folder) {
        if (!plain(folder)) {
            return null;
        }
        String key = keyOf(folder);
        List<String> candidates = key == null ? this.all : this.byFolder.getOrDefault(key, List.of());
        if (folder.equals(key)) {
            return candidates;
        }
        List<String> found = new ArrayList<>();
        for (String name : candidates) {
            if (name.startsWith(folder)) {
                found.add(name);
            }
        }
        return found;
    }

    public static boolean visit(JarContents contents, String folder, JarResourceVisitor visitor) {
        JarContentsIndex index = of(contents);
        List<String> names = index == null ? null : index.under(folder);
        if (names == null) {
            return false;
        }
        if (LaunchBridge.feature("verify", false)) {
            verify(contents, folder, names);
        }
        for (String name : names) {
            JarResource resource = contents.get(name);
            if (resource != null) {
                visitor.visit(name, resource);
            }
        }
        return true;
    }

    private static void verify(JarContents contents, String folder, List<String> names) {
        List<String> theirs = new ArrayList<>();
        contents.visitContent(folder, (name, resource) -> theirs.add(name));
        if (!theirs.equals(names)) {
            LogUtils.getLogger().error("VERIFY MISMATCH: listing {} of {}: {} files instead of {}", folder, contents, names.size(), theirs.size());
        }
    }
}
