package dev.denismasterherobrine.argentum.common;

import dev.denismasterherobrine.argentum.LaunchBridge;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Set;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.PathPackResources;

public final class NamespaceIndex {
    private final IntOpenHashSet hashes = new IntOpenHashSet();
    private final Set<PackResources> packs = new ReferenceOpenHashSet<>();

    private NamespaceIndex() {}

    public static NamespaceIndex of(Iterable<PackResources> packs, PackType type, String namespace) {
        NamespaceIndex index = new NamespaceIndex();
        String folder = type.getDirectory() + "/" + namespace + "/";
        for (PackResources pack : packs) {
            if (pack != null && pack.getClass() == PathPackResources.class) {
                Path root = ((IndexedRoot) pack).argentum$root();
                String[] names = LaunchBridge.packIndex(root);
                if (names != null) {
                    index.packs.add(pack);
                    int i = Arrays.binarySearch(names, folder);
                    for (i = i < 0 ? -i - 1 : i; i < names.length && names[i].startsWith(folder); i++) {
                        index.add(names[i], folder.length());
                    }
                }
            }
        }
        return index.packs.size() < 4 ? null : index;
    }

    private void add(String name, int from) {
        int h = 0;
        for (int i = from; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == '/') {
                this.hashes.add(h);
            }
            h = 31 * h + c;
        }
        this.hashes.add(h);
    }

    public boolean absent(PackResources pack, String path) {
        return !this.hashes.contains(path.hashCode()) && this.packs.contains(pack);
    }

    public interface IndexedRoot {
        Path argentum$root();
    }
}
