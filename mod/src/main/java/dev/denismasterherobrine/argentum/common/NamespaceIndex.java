package dev.denismasterherobrine.argentum.common;

import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;

public final class NamespaceIndex {
    private final IntOpenHashSet hashes = new IntOpenHashSet();
    private final Set<PackResources> packs = new ReferenceOpenHashSet<>();

    private NamespaceIndex() {}

    public static NamespaceIndex of(Iterable<PackResources> packs, PackType type, String namespace) {
        NamespaceIndex index = new NamespaceIndex();
        String folder = type.getDirectory() + "/" + namespace + "/";
        for (PackResources pack : packs) {
            Names names = pack instanceof Indexed indexed ? indexed.argentum$names(folder) : null;
            if (names != null) {
                index.packs.add(pack);
                for (String name : names.names()) {
                    index.add(name, names.from());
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

    // The files of a pack in a folder; the first "from" characters of each name are the folder.
    public record Names(List<String> names, int from) {}

    public interface Indexed {
        // Null when the pack has no index, or is of a class that looks for files in its own way.
        Names argentum$names(String folder);
    }
}
