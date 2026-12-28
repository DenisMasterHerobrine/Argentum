package dev.denismasterherobrine.argentum.common;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public final class ZipPackIndex {
    private final ZipFile zip;
    private final String[] names;
    private final ZipEntry[] entries;
    // Packs are listed when resources load. A large pack has half a million entries, which would stay for the whole session.
    public final UntilIdle listed = new UntilIdle();

    private ZipPackIndex(ZipFile zip, String[] names, ZipEntry[] entries) {
        this.zip = zip;
        this.names = names;
        this.entries = entries;
    }

    public static ZipPackIndex build(ZipFile zip) {
        List<ZipEntry> list = new ArrayList<>(Math.max(16, zip.size()));
        Enumeration<? extends ZipEntry> e = zip.entries();
        while (e.hasMoreElements()) {
            list.add(e.nextElement());
        }
        list.sort(Comparator.comparing(ZipEntry::getName));
        String[] names = new String[list.size()];
        ZipEntry[] entries = new ZipEntry[list.size()];
        for (int i = 0; i < names.length; i++) {
            entries[i] = list.get(i);
            names[i] = entries[i].getName();
        }
        return new ZipPackIndex(zip, names, entries);
    }

    public boolean isFor(ZipFile zip) {
        return this.zip == zip;
    }

    public Enumeration<ZipEntry> entriesUnder(String prefix) {
        this.listed.used();
        int from = lowerBound(prefix);
        int to = from;
        while (to < names.length && names[to].startsWith(prefix)) {
            to++;
        }
        if (from == to) {
            return Collections.emptyEnumeration();
        }
        return Collections.enumeration(Arrays.asList(entries).subList(from, to));
    }

    public boolean absent(String name) {
        int i = lowerBound(name);
        if (i < names.length && names[i].equals(name)) {
            return false;
        }
        String directory = name + "/";
        i = lowerBound(directory);
        return i >= names.length || !names[i].equals(directory);
    }

    private int lowerBound(String key) {
        int lo = 0;
        int hi = names.length;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (names[mid].compareTo(key) < 0) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }
}
