package dev.denismasterherobrine.argentum.common;

import com.mojang.logging.LogUtils;
import dev.denismasterherobrine.argentum.LaunchBridge;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import net.minecraft.FileUtil;
import net.minecraft.Util;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.resources.IoSupplier;

public final class PackListing {
    private PackListing() {}

    public static boolean list(Path root, PackType type, String namespace, String path, PackResources.ResourceOutput output) {
        String[] names = LaunchBridge.packIndex(root);
        if (names == null || !plainSegment(namespace) || !plainPath(path)) {
            return false;
        }
        if (LaunchBridge.feature("verify", false)) {
            verify(root, names, type, namespace, path);
        }
        list(root.getFileSystem(), names, type, namespace, path, output);
        return true;
    }

    private static void list(FileSystem fs, String[] names, PackType type, String namespace, String path, PackResources.ResourceOutput output) {
        String folder = type.getDirectory() + "/" + namespace + "/";
        int exact = Arrays.binarySearch(names, folder + path);
        if (exact >= 0) {
            accept(fs, names[exact], folder, namespace, output);
            return;
        }
        String under = folder + path + "/";
        int i = Arrays.binarySearch(names, under);
        for (i = i < 0 ? -i - 1 : i; i < names.length && names[i].startsWith(under); i++) {
            accept(fs, names[i], folder, namespace, output);
        }
    }

    private static void accept(FileSystem fs, String name, String folder, String namespace, PackResources.ResourceOutput output) {
        String path = name.substring(folder.length());
        ResourceLocation location = ResourceLocation.tryBuild(namespace, path);
        if (location == null) {
            Util.logAndPauseIfInIde(String.format(Locale.ROOT, "Invalid path in pack: %s:%s, ignoring", namespace, path));
        } else {
            output.accept(location, new IndexedFile(fs, name));
        }
    }

    private record IndexedFile(FileSystem fs, String name) implements IoSupplier<InputStream> {
        @Override
        public InputStream get() throws IOException {
            return Files.newInputStream(this.fs.getPath(this.name));
        }
    }

    private static boolean plainPath(String path) {
        int from = 0;
        while (true) {
            int slash = path.indexOf('/', from);
            if (!plainSegment(slash < 0 ? path.substring(from) : path.substring(from, slash))) {
                return false;
            }
            if (slash < 0) {
                return true;
            }
            from = slash + 1;
        }
    }

    private static boolean plainSegment(String s) {
        if (s.isEmpty() || s.equals(".") || s.equals("..")) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!(c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '_' || c == '-' || c == '.')) {
                return false;
            }
        }
        return true;
    }

    private static void verify(Path root, String[] names, PackType type, String namespace, String path) {
        Set<String> mine = new TreeSet<>();
        list(root.getFileSystem(), names, type, namespace, path, (location, supplier) -> mine.add(location.toString()));
        Set<String> theirs = new TreeSet<>();
        Path folder = root.resolve(type.getDirectory()).resolve(namespace);
        FileUtil.decomposePath(path).ifSuccess(parts -> PathPackResources.listPath(namespace, folder, parts, (location, supplier) -> theirs.add(location.toString())));
        if (!mine.equals(theirs)) {
            LogUtils.getLogger().error("VERIFY MISMATCH: listing {}:{} of {}: {} resources instead of {}", namespace, path, root.getFileSystem(), mine.size(), theirs.size());
        }
    }
}
