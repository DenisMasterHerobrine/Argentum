package dev.denismasterherobrine.argentum.launch.io;

import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.FileSystem;
import java.util.Arrays;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

final class DirectClassReads {
    private static final int END_SIG = 0x06054b50, CEN_SIG = 0x02014b50, LOC_SIG = 0x04034b50;
    private static final int END = 22, CEN = 46, LOC = 30;
    private static final int MAX_CLASS = 16 << 20;
    private static final ConcurrentLinkedQueue<Inflater> INFLATERS = new ConcurrentLinkedQueue<>();

    private final ByteBuffer map;
    private final int base;
    private final long[] entries;

    private DirectClassReads(ByteBuffer map, int base, long[] entries) {
        this.map = map;
        this.base = base;
        this.entries = entries;
    }

    static DirectClassReads of(FileSystem zip) {
        try {
            SeekableByteChannel channel = ZipFsTuner.channel(zip);
            return channel instanceof MappedReadChannel mapped ? of(mapped.buffer()) : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static DirectClassReads of(ByteBuffer buffer) {
        ByteBuffer map = buffer.order(ByteOrder.LITTLE_ENDIAN);
        int size = map.capacity();
        int end = -1;
        for (int pos = size - END; pos >= 0 && pos >= size - END - 0xFFFF; pos--) {
            if (map.getInt(pos) == END_SIG && pos + END + (map.getShort(pos + 20) & 0xFFFF) == size) {
                end = pos;
                break;
            }
        }
        if (end < 0) {
            return null;
        }
        int total = map.getShort(end + 10) & 0xFFFF;
        long cenLength = map.getInt(end + 12) & 0xFFFFFFFFL;
        long cenOffset = map.getInt(end + 16) & 0xFFFFFFFFL;
        long cen = end - cenLength;
        long base = cen - cenOffset;
        if (total == 0xFFFF || cenLength == 0xFFFFFFFFL || cenOffset == 0xFFFFFFFFL || cen < 0 || base < 0) {
            return null;
        }
        long[] entries = new long[total];
        int n = 0;
        int pos = (int) cen;
        while (pos + CEN <= end) {
            if (map.getInt(pos) != CEN_SIG) {
                return null;
            }
            int nameLength = map.getShort(pos + 28) & 0xFFFF;
            int next = pos + CEN + nameLength + (map.getShort(pos + 30) & 0xFFFF) + (map.getShort(pos + 32) & 0xFFFF);
            if (next > end) {
                return null;
            }
            int hash = classNameHash(map, pos + CEN, nameLength);
            if (hash != 0) {
                if (n == entries.length) {
                    return null;
                }
                entries[n++] = (long) hash << 32 | pos;
            }
            pos = next;
        }
        entries = Arrays.copyOf(entries, n);
        Arrays.sort(entries);
        return new DirectClassReads(map, (int) base, entries);
    }

    private static int classNameHash(ByteBuffer map, int at, int length) {
        if (length <= 6 || map.get(at + length - 1) != 's' || map.get(at + length - 6) != '.' || map.get(at + length - 5) != 'c') {
            return 0;
        }
        int hash = 0;
        for (int i = 0; i < length; i++) {
            byte b = map.get(at + i);
            if (b < 0) {
                return 0;
            }
            hash = 31 * hash + b;
        }
        return hash;
    }

    boolean has(String name) {
        int hash = name.hashCode();
        int i = Arrays.binarySearch(entries, (long) hash << 32);
        for (i = i < 0 ? -i - 1 : i; i < entries.length && (int) (entries[i] >> 32) == hash; i++) {
            if (named((int) entries[i], name)) {
                return true;
            }
        }
        return false;
    }

    byte[] read(String name) {
        int hash = name.hashCode();
        int i = Arrays.binarySearch(entries, (long) hash << 32);
        i = i < 0 ? -i - 1 : i;
        int found = -1;
        for (; i < entries.length && (int) (entries[i] >> 32) == hash; i++) {
            int cen = (int) entries[i];
            if (named(cen, name)) {
                if (found >= 0) {
                    return null;
                }
                found = cen;
            }
        }
        return found < 0 ? null : read(found);
    }

    private boolean named(int cen, String name) {
        int length = map.getShort(cen + 28) & 0xFFFF;
        if (length != name.length()) {
            return false;
        }
        for (int i = length - 1; i >= 0; i--) {
            if (map.get(cen + CEN + i) != name.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    private byte[] read(int cen) {
        int method = map.getShort(cen + 10) & 0xFFFF;
        int compressed = map.getInt(cen + 20);
        int size = map.getInt(cen + 24);
        long local = base + (map.getInt(cen + 42) & 0xFFFFFFFFL);
        if ((map.getShort(cen + 8) & 1) != 0 || size <= 0 || size > MAX_CLASS || compressed <= 0 || local + LOC > map.capacity() || map.getInt((int) local) != LOC_SIG) {
            return null;
        }
        long data = local + LOC + (map.getShort((int) local + 26) & 0xFFFF) + (map.getShort((int) local + 28) & 0xFFFF);
        if (data + compressed >= map.capacity()) {
            return null;
        }
        byte[] out = new byte[size];
        if (method == 0) {
            if (compressed != size) {
                return null;
            }
            map.get((int) data, out);
            return out;
        }
        if (method != 8) {
            return null;
        }
        Inflater inflater = INFLATERS.poll();
        if (inflater == null) {
            inflater = new Inflater(true);
        }
        boolean usable = false;
        try {
            // One byte more than the data: zlib may want it to see the end.
            inflater.setInput(map.slice((int) data, compressed + 1));
            int n = 0;
            while (n < size) {
                int got = inflater.inflate(out, n, size - n);
                if (got == 0 && (inflater.finished() || inflater.needsInput() || inflater.needsDictionary())) {
                    return null;
                }
                n += got;
            }
            usable = true;
            return out;
        } catch (DataFormatException e) {
            return null;
        } finally {
            if (usable) {
                inflater.reset();
                INFLATERS.offer(inflater);
            } else {
                inflater.end();
            }
        }
    }

    static void startupOver() {
        for (Inflater i = INFLATERS.poll(); i != null; i = INFLATERS.poll()) {
            i.end();
        }
    }

    static final class Bytes extends ByteArrayInputStream {
        Bytes(byte[] bytes) {
            super(bytes);
        }

        @Override
        public synchronized byte[] readAllBytes() {
            if (this.pos == 0 && this.count == this.buf.length) {
                this.pos = this.count;
                return this.buf;
            }
            return super.readAllBytes();
        }
    }
}
