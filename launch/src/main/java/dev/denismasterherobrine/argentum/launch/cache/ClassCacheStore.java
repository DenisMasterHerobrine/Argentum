package dev.denismasterherobrine.argentum.launch.cache;

import dev.denismasterherobrine.argentum.launch.Internals;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.CRC32C;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ClassCacheStore {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/cache");
    private static final int INDEX_MAGIC = 0x41524743;
    private static final int INDEX_FORMAT = 3;
    private static final int RECORD_MAGIC = 0xA6C1A55E;
    private static final int PRUNE_DAYS = 30;
    private static final int MAX_FILE = Integer.MAX_VALUE - 64;
    private static final long MAX_STRAY = 768L << 20;
    private static final Pending STRAY_COPIED = new Pending("", 0, 0, 0, 0, (byte) 0, null, null);
    private static final long WRITER_LOCK = Long.MAX_VALUE - 1;
    public static final String[] REASONS = {"classloading", "mixin", "computing_frames"};
    static final byte UNCHANGED = 0;
    static final byte BYTES = 1;

    private static final int HEADER = 48;
    private static final int SEGMENT_ROW = 12;
    private static final int SLOT = 56;
    private static final int S_NAME = 0, S_INPUT = 8, S_KEY = 16, S_DEPS = 24, S_OUT = 32, S_OUT_LEN = 36, S_EXTRA_LEN = 40, S_SEGMENT = 44,
            S_LAST_USED = 48, S_KIND = 52, S_REASON = 53, S_FLAGS = 54;
    private static final byte FLAG_HIERARCHY_CHECKED = 1;

    static final class Entry {
        private final Base base;
        private final int slot;
        private final int segment;
        private final int outOffset;
        private final int outLength;
        private final int extraLength;
        final long inputHash;
        final long keyHash;
        final long depsHash;
        final byte kind;
        final boolean hierarchyChecked;
        private final Pending pending;

        private Entry(Base base, int slot, int segment, int outOffset, int outLength, int extraLength, long inputHash, long keyHash, long depsHash,
                      byte kind, boolean hierarchyChecked, Pending pending) {
            this.base = base;
            this.slot = slot;
            this.segment = segment;
            this.outOffset = outOffset;
            this.outLength = outLength;
            this.extraLength = extraLength;
            this.inputHash = inputHash;
            this.keyHash = keyHash;
            this.depsHash = depsHash;
            this.kind = kind;
            this.hierarchyChecked = hierarchyChecked;
            this.pending = pending;
        }

        boolean ofThisLaunch() {
            return base == null;
        }
    }

    record Pending(String name, int reason, long inputHash, long keyHash, long depsHash, byte kind, byte[] out, byte[] extra) {}

    private static final class Fresh {
        final int reason;
        final long inputHash, keyHash, depsHash;
        final byte kind;
        final int outLength, extraLength;
        volatile Pending pending;
        volatile int outOffset = -1;

        Fresh(Pending p) {
            reason = p.reason();
            inputHash = p.inputHash();
            keyHash = p.keyHash();
            depsHash = p.depsHash();
            kind = p.kind();
            outLength = p.out() == null ? 0 : p.out().length;
            extraLength = p.extra() == null ? 0 : p.extra().length;
            pending = p;
        }
    }

    private static final class Base {
        final int number;
        final ByteBuffer index;
        final int slots0;
        final int mask;
        final int records;
        final long hierarchy;
        final Map<Integer, ByteBuffer> segments = new HashMap<>();
        final Map<Integer, Long> segmentLengths = new TreeMap<>();
        final AtomicIntegerArray used;

        Base(int number, ByteBuffer index, int slots0, int capacity, int records, long hierarchy) {
            this.number = number;
            this.index = index;
            this.slots0 = slots0;
            this.mask = capacity - 1;
            this.records = records;
            this.hierarchy = hierarchy;
            this.used = new AtomicIntegerArray((capacity + 31) >>> 5);
        }

        int capacity() {
            return mask + 1;
        }

        int at(int slot) {
            return slots0 + slot * SLOT;
        }

        int find(long nameHash) {
            int slot = firstSlot(nameHash, mask);
            for (int n = 0; n <= mask; n++) {
                long h = index.getLong(at(slot) + S_NAME);
                if (h == nameHash) {
                    return slot;
                }
                if (h == 0) {
                    return -1;
                }
                slot = (slot + 1) & mask;
            }
            return -1;
        }

        boolean isUsed(int slot) {
            return (used.get(slot >>> 5) & (1 << slot)) != 0;
        }

        void markUsed(int slot) {
            int word = slot >>> 5;
            int bit = 1 << slot;
            for (int v = used.get(word); (v & bit) == 0; v = used.get(word)) {
                if (used.compareAndSet(word, v, v | bit)) {
                    return;
                }
            }
        }
    }

    private static int firstSlot(long nameHash, int mask) {
        return (int) (nameHash >>> 17) & mask;
    }

    private final Path dir;
    private final long envHash;
    private final int today = (int) LocalDate.now().toEpochDay();
    private volatile Base base;
    private final Map<Long, Fresh> fresh = new ConcurrentHashMap<>();
    private final LinkedBlockingQueue<Pending> queue = new LinkedBlockingQueue<>();
    private final AtomicLong bytesWritten = new AtomicLong();
    private final AtomicLong recordsWritten = new AtomicLong();
    private volatile int newSegment = -1;
    private volatile FileChannel newSegmentReader;
    private volatile boolean closed;
    private volatile boolean dirty;
    private volatile long hierarchyHash;
    private Thread writer;
    private long loadedBytes;

    private ClassCacheStore(Path dir, long envHash) {
        this.dir = dir;
        this.envHash = envHash;
    }

    public static final class Prepared {
        private final Path dir;
        private final long envHash;
        private final Base base;

        private Prepared(Path dir, long envHash, Base base) {
            this.dir = dir;
            this.envHash = envHash;
            this.base = base;
        }

        List<Path> files() {
            List<Path> out = new ArrayList<>();
            for (int id : base.segmentLengths.keySet()) {
                out.add(segmentPath(dir, id));
            }
            return out;
        }
    }

    static Prepared prepare(Path dir) {
        try {
            if (!Files.isDirectory(dir)) {
                return null;
            }
            compactIfRequested(dir);
            for (int number : indexNumbers(dir)) {
                Object[] opened = openIndex(dir, number);
                if (opened != null) {
                    return new Prepared(dir, (Long) opened[0], (Base) opened[1]);
                }
            }
        } catch (Throwable t) {
            LOG.debug("Class cache could not be opened ahead", t);
        }
        return null;
    }

    public static ClassCacheStore open(Path dir, long envHash, Prepared prepared) {
        ClassCacheStore store = new ClassCacheStore(dir, envHash);
        try {
            Files.createDirectories(dir);
            if (prepared == null) {
                prepared = prepare(dir);
            }
            if (prepared == null) {
                store.wipe();
            } else if (prepared.envHash != envHash) {
                LOG.info("Class cache built by another environment (loader, Java, mods' launch plugins or Argentum changed); starting over");
                unmap(prepared.base);
                store.wipe();
            } else {
                store.base = prepared.base;
                store.readStraySegments();
                for (Long length : prepared.base.segmentLengths.values()) {
                    store.loadedBytes += length;
                }
                store.deleteUnlisted();
            }
        } catch (Throwable t) {
            LOG.warn("Class cache unreadable; starting empty", t);
            store.base = null;
            store.fresh.clear();
        }
        return store;
    }

    private static List<Integer> indexNumbers(Path dir) throws IOException {
        List<Integer> numbers = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, "index-*.bin")) {
            for (Path p : ds) {
                Integer n = number(p, "index-");
                if (n != null) {
                    numbers.add(n);
                }
            }
        }
        numbers.sort(Comparator.reverseOrder());
        return numbers;
    }

    private static Object[] openIndex(Path dir, int number) {
        Path file = indexPath(dir, number);
        Base base = null;
        try {
            long size = Files.size(file);
            if (size < HEADER || size > MAX_FILE) {
                return null;
            }
            ByteBuffer index = map(file, size);
            int capacity = index.getInt(16);
            int segments = index.getInt(24);
            long slots0 = HEADER + (long) segments * SEGMENT_ROW;
            if (index.getInt(0) != INDEX_MAGIC || index.getInt(4) != INDEX_FORMAT || Integer.bitCount(capacity) != 1 || capacity < 0
                    || segments < 0 || slots0 + (long) capacity * SLOT != size || index.getLong(40) != checksum(index, segments)) {
                Internals.unmap(index);
                return null;
            }
            base = new Base(number, index, (int) slots0, capacity, index.getInt(20), index.getLong(32));
            for (int i = 0; i < segments; i++) {
                int id = index.getInt(HEADER + i * SEGMENT_ROW);
                long length = index.getLong(HEADER + i * SEGMENT_ROW + 4);
                Path p = segmentPath(dir, id);
                if (length < 0 || length > MAX_FILE || !Files.isRegularFile(p) || Files.size(p) < length) {
                    unmap(base);
                    return null;
                }
                base.segments.put(id, map(p, length));
                base.segmentLengths.put(id, length);
            }
            return new Object[] {index.getLong(8), base};
        } catch (IOException | RuntimeException e) {
            LOG.debug("Class cache index {} unreadable", file, e);
            unmap(base);
            return null;
        }
    }

    private static long checksum(ByteBuffer index, int segments) {
        long h = 0x6A09E667F3BCC909L;
        for (int i = 0; i < 40; i += 8) {
            h = ClassBytes.mix(h, index.getLong(i));
        }
        for (int i = 0; i < segments * SEGMENT_ROW; i += 4) {
            h = ClassBytes.mix(h, index.getInt(HEADER + i));
        }
        return h;
    }

    private static ByteBuffer map(Path file, long length) throws IOException {
        if (length == 0) {
            return ByteBuffer.allocate(0).order(ByteOrder.LITTLE_ENDIAN);
        }
        try (FileChannel ch = FileChannel.open(file, StandardOpenOption.READ)) {
            return ch.map(FileChannel.MapMode.READ_ONLY, 0, length).order(ByteOrder.LITTLE_ENDIAN);
        }
    }

    private static void unmap(Base b) {
        if (b == null) {
            return;
        }
        List<ByteBuffer> all = new ArrayList<>(b.segments.values());
        all.add(b.index);
        b.segments.clear();
        for (ByteBuffer buffer : all) {
            if (buffer instanceof MappedByteBuffer) {
                Internals.unmap(buffer);
            }
        }
    }

    private void readStraySegments() throws IOException {
        int newest = newestListed(base);
        List<Integer> stray = new ArrayList<>();
        long bytes = 0;
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, "seg-*.bin")) {
            for (Path p : ds) {
                Integer id = number(p, "seg-");
                if (id != null && id > newest && !beingWritten(p)) {
                    stray.add(id);
                    bytes += Files.size(p);
                }
            }
        }
        if (stray.isEmpty()) {
            return;
        }
        stray.sort(null);
        Map<Long, Pending> latest = new LinkedHashMap<>();
        if (bytes <= MAX_STRAY) {
            for (int id : stray) {
                try {
                    scanSegment(segmentPath(dir, id), latest);
                } catch (IOException | RuntimeException e) {
                    LOG.debug("Class cache segment {} unreadable", id, e);
                }
            }
        }
        int kept = 0;
        for (Pending p : latest.values()) {
            if (!listed(p)) {
                put(p);
                kept++;
            }
        }
        LOG.info("Class cache: {} of {} records in {} segments ({} MB) that no index covers are taken over", kept, latest.size(), stray.size(), bytes >> 20);
        straySegments = stray;
        ensureWriter();
        queue.add(STRAY_COPIED);
    }

    private static boolean beingWritten(Path segment) {
        try (FileChannel ch = FileChannel.open(segment, StandardOpenOption.WRITE)) {
            java.nio.channels.FileLock lock = ch.tryLock(WRITER_LOCK, 1, false);
            if (lock == null) {
                return true;
            }
            lock.release();
            return false;
        } catch (IOException | RuntimeException e) {
            return true;
        }
    }

    private volatile List<Integer> straySegments = List.of();

    private void deleteStraySegments() {
        for (int id : straySegments) {
            deleteQuietly(segmentPath(dir, id));
        }
        straySegments = List.of();
    }

    private boolean listed(Pending p) {
        Base b = base;
        int slot = b == null ? -1 : b.find(nameHash(p.name(), p.reason()));
        if (slot < 0) {
            return false;
        }
        int at = b.at(slot);
        return b.index.getLong(at + S_INPUT) == p.inputHash() && b.index.getLong(at + S_KEY) == p.keyHash() && b.index.getLong(at + S_DEPS) == p.depsHash();
    }

    private static int newestListed(Base b) {
        return b.segmentLengths.keySet().stream().mapToInt(Integer::intValue).max().orElse(-1);
    }

    private static void scanSegment(Path p, Map<Long, Pending> into) throws IOException {
        long size = Files.size(p);
        if (size == 0 || size > MAX_FILE) {
            return;
        }
        ByteBuffer mapped = map(p, size);
        ByteBuffer buf = mapped.duplicate().order(ByteOrder.BIG_ENDIAN);
        int pos = 0;
        while ((long) pos + 8 <= size) {
            int len = buf.getInt(pos + 4);
            if (buf.getInt(pos) != RECORD_MAGIC || len < 0 || (long) pos + 8 + len + 4 > size) {
                break;
            }
            byte[] payload = new byte[len];
            buf.get(pos + 8, payload, 0, len);
            CRC32C crc = new CRC32C();
            crc.update(payload);
            if ((int) crc.getValue() != buf.getInt(pos + 8 + len)) {
                break;
            }
            Pending r = parse(payload);
            if (r != null) {
                into.put(nameHash(r.name(), r.reason()), r);
            }
            pos += 8 + len + 4;
        }
        Internals.unmap(mapped);
    }

    private void wipe() {
        base = null;
        fresh.clear();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
            for (Path p : ds) {
                String n = p.getFileName().toString();
                if (n.startsWith("seg-") || n.startsWith("index") || n.equals("compact.request")) {
                    deleteQuietly(p);
                }
            }
        } catch (IOException ignored) {
            // nothing to delete
        }
    }

    private void deleteUnlisted() {
        Base b = base;
        int newest = newestListed(b);
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
            for (Path p : ds) {
                String n = p.getFileName().toString();
                Integer index = number(p, "index-");
                Integer segment = number(p, "seg-");
                if (n.equals("index.bin") || n.endsWith(".tmp") && n.startsWith("index") || index != null && index < b.number
                        || segment != null && segment < newest && !b.segmentLengths.containsKey(segment)) {
                    deleteQuietly(p);
                }
            }
        } catch (IOException ignored) {
            // nothing to clean
        }
    }

    private static void deleteQuietly(Path p) {
        try {
            Files.deleteIfExists(p);
        } catch (IOException ignored) {
            // still mapped (by this or another running game): no index in use lists it, the next start deletes it
        }
    }

    int size() {
        Base b = base;
        return (b == null ? 0 : b.records) + fresh.size();
    }

    long loadedBytes() {
        return loadedBytes;
    }

    private static long nameHash(String name, int reason) {
        long h = ClassBytes.mix(ClassBytes.mixStrong(0x9E3779B97F4A7C15L, name), reason + 1);
        return h == 0 ? 1 : h;
    }

    Entry get(String name, int reason) {
        long hash = nameHash(name, reason);
        Fresh f = fresh.isEmpty() ? null : fresh.get(hash);
        if (f != null) {
            Pending pending = f.pending; // Read before the offset: once it is gone, the offset is there.
            return new Entry(null, -1, newSegment, f.outOffset, f.outLength, f.extraLength, f.inputHash, f.keyHash, f.depsHash, f.kind, true, pending);
        }
        Base b = base;
        if (b == null) {
            return null;
        }
        int slot = b.find(hash);
        if (slot < 0) {
            return null;
        }
        ByteBuffer x = b.index;
        int at = b.at(slot);
        boolean checked = (x.get(at + S_FLAGS) & FLAG_HIERARCHY_CHECKED) != 0 && b.hierarchy != 0 && b.hierarchy == hierarchyHash;
        return new Entry(b, slot, x.getInt(at + S_SEGMENT), x.getInt(at + S_OUT), x.getInt(at + S_OUT_LEN), x.getInt(at + S_EXTRA_LEN),
                x.getLong(at + S_INPUT), x.getLong(at + S_KEY), x.getLong(at + S_DEPS), x.get(at + S_KIND), checked, null);
    }

    void hierarchy(long hash) {
        hierarchyHash = hash;
    }

    void touch(Entry e) {
        if (e.base != null) {
            e.base.markUsed(e.slot);
        }
    }

    byte[] output(Entry e) {
        if (e.pending != null) {
            return e.pending.out();
        }
        return read(e, e.outOffset, e.outLength);
    }

    byte[] extra(Entry e) {
        if (e.pending != null) {
            return e.pending.extra();
        }
        return e.outOffset < 0 ? null : read(e, e.outOffset + e.outLength + 4, e.extraLength);
    }

    private byte[] read(Entry e, int offset, int length) {
        if (offset < 0) {
            return null;
        }
        if (e.base == null) {
            return readNewSegment(e.segment, offset, length);
        }
        ByteBuffer buf = e.base.segments.get(e.segment);
        if (buf == null || (long) offset + length > buf.capacity()) {
            return null;
        }
        byte[] out = new byte[length];
        buf.get(offset, out, 0, length);
        return out;
    }

    private byte[] readNewSegment(int segment, int offset, int length) {
        try {
            FileChannel ch = newSegmentReader;
            if (ch == null) {
                synchronized (fresh) {
                    ch = newSegmentReader;
                    if (ch == null) {
                        ch = FileChannel.open(segmentPath(dir, segment), StandardOpenOption.READ);
                        newSegmentReader = ch;
                    }
                }
            }
            ByteBuffer out = ByteBuffer.allocate(length);
            while (out.hasRemaining()) {
                if (ch.read(out, offset + out.position()) < 0) {
                    return null;
                }
            }
            return out.array();
        } catch (IOException e) {
            return null;
        }
    }

    void put(Pending p) {
        if (closed) {
            return;
        }
        ensureWriter();
        fresh.put(nameHash(p.name(), p.reason()), new Fresh(p));
        dirty = true;
        queue.add(p);
    }

    long recordsWritten() {
        return recordsWritten.get();
    }

    long bytesWritten() {
        return bytesWritten.get();
    }

    private static Pending parse(byte[] payload) {
        try {
            ByteBuffer b = ByteBuffer.wrap(payload);
            byte[] nameBytes = new byte[b.getShort() & 0xFFFF];
            b.get(nameBytes);
            int reason = b.get();
            long inputHash = b.getLong();
            long keyHash = b.getLong();
            long depsHash = b.getLong();
            byte kind = b.get();
            byte[] out = new byte[b.getInt()];
            b.get(out);
            byte[] extra = new byte[b.getInt()];
            b.get(extra);
            if (b.hasRemaining() || reason < 0 || reason >= REASONS.length) {
                return null;
            }
            return new Pending(new String(nameBytes, StandardCharsets.UTF_8), reason, inputHash, keyHash, depsHash, kind, kind == BYTES ? out : null, extra);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static byte[] serialize(Pending p) {
        byte[] name = p.name().getBytes(StandardCharsets.UTF_8);
        int outLen = p.out() == null ? 0 : p.out().length;
        int extraLen = p.extra() == null ? 0 : p.extra().length;
        ByteBuffer b = ByteBuffer.allocate(outOffsetInPayload(name.length) + outLen + 4 + extraLen);
        b.putShort((short) name.length).put(name).put((byte) p.reason()).putLong(p.inputHash()).putLong(p.keyHash()).putLong(p.depsHash())
                .put(p.kind()).putInt(outLen);
        if (outLen > 0) {
            b.put(p.out());
        }
        b.putInt(extraLen);
        if (extraLen > 0) {
            b.put(p.extra());
        }
        return b.array();
    }

    private static int outOffsetInPayload(int nameBytes) {
        return 2 + nameBytes + 1 + 24 + 1 + 4;
    }

    private static Path segmentPath(Path dir, int id) {
        return dir.resolve(String.format("seg-%06d.bin", id));
    }

    private static Path indexPath(Path dir, int number) {
        return dir.resolve(String.format("index-%06d.bin", number));
    }

    private static Integer number(Path p, String prefix) {
        String n = p.getFileName().toString();
        try {
            return n.startsWith(prefix) && n.endsWith(".bin") ? Integer.valueOf(n.substring(prefix.length(), n.length() - 4)) : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private void ensureWriter() {
        if (newSegment >= 0 || closed) {
            return;
        }
        synchronized (queue) {
            if (newSegment >= 0 || closed) {
                return;
            }
            int id = 0;
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, "seg-*.bin")) {
                for (Path p : ds) {
                    Integer known = number(p, "seg-");
                    if (known != null) {
                        id = Math.max(id, known + 1);
                    }
                }
            } catch (IOException ignored) {
                // an id in use is skipped below
            }
            FileChannel ch = null;
            for (int attempt = 0; ch == null && attempt < 16; attempt++) {
                try {
                    ch = FileChannel.open(segmentPath(dir, id), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                    ch.tryLock(WRITER_LOCK, 1, false); // Held until the channel is closed.
                } catch (FileAlreadyExistsException e) {
                    id++;
                } catch (IOException e) {
                    LOG.warn("Class cache: cannot write to {}", dir, e);
                    break;
                }
            }
            if (ch == null) {
                closed = true;
                return;
            }
            FileChannel channel = ch;
            writer = new Thread(() -> writeLoop(channel), "argentum-class-cache-writer");
            writer.setDaemon(true);
            writer.setPriority(Thread.NORM_PRIORITY - 1);
            newSegment = id;
            writer.start();
        }
    }

    private void writeLoop(FileChannel channel) {
        try (FileChannel ch = channel) {
            long pos = 0;
            ByteArrayOutputStream batch = new ByteArrayOutputStream(1 << 20);
            while (true) {
                Pending first = queue.poll(250, TimeUnit.MILLISECONDS);
                if (first == null) {
                    if (closed) {
                        break;
                    }
                    continue;
                }
                List<Pending> drained = new ArrayList<>();
                drained.add(first);
                queue.drainTo(drained, 1023);
                boolean strayCopied = drained.removeIf(r -> r == STRAY_COPIED);
                batch.reset();
                int[] offsets = new int[drained.size()];
                for (int i = 0; i < offsets.length; i++) {
                    Pending r = drained.get(i);
                    byte[] payload = serialize(r);
                    CRC32C crc = new CRC32C();
                    crc.update(payload);
                    long start = pos + batch.size() + 8;
                    if (start + payload.length > MAX_FILE) {
                        throw new IOException("segment full");
                    }
                    writeInt(batch, RECORD_MAGIC);
                    writeInt(batch, payload.length);
                    batch.write(payload);
                    writeInt(batch, (int) crc.getValue());
                    offsets[i] = (int) start + outOffsetInPayload(r.name().getBytes(StandardCharsets.UTF_8).length);
                }
                ByteBuffer out = ByteBuffer.wrap(batch.toByteArray());
                while (out.hasRemaining()) {
                    pos += ch.write(out);
                }
                for (int i = 0; i < offsets.length; i++) {
                    Pending r = drained.get(i);
                    Fresh f = fresh.get(nameHash(r.name(), r.reason()));
                    if (f != null && f.pending == r) {
                        f.outOffset = offsets[i];
                        f.pending = null;
                    }
                }
                bytesWritten.set(pos);
                recordsWritten.addAndGet(drained.size());
                if (strayCopied) {
                    ch.force(false);
                    deleteStraySegments();
                }
            }
            ch.force(false);
        } catch (Throwable t) {
            LOG.warn("Class cache writer stopped", t);
            closed = true;
        }
    }

    private static void writeInt(OutputStream o, int v) throws IOException {
        o.write(v >>> 24);
        o.write(v >>> 16);
        o.write(v >>> 8);
        o.write(v);
    }

    synchronized void flush(boolean finalFlush, long timeoutMillis) {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (!queue.isEmpty() && writer != null && writer.isAlive() && System.currentTimeMillis() < deadline) {
            if (!pause(20)) {
                return;
            }
        }
        long last = -1;
        while (writer != null && recordsWritten.get() != last && System.currentTimeMillis() < deadline) {
            last = recordsWritten.get();
            if (!pause(30)) {
                return;
            }
        }
        if (finalFlush) {
            closed = true;
        }
        try {
            if (dirty || usageChanged()) {
                dirty = false;
                writeIndex();
            }
        } catch (Throwable t) {
            LOG.warn("Could not write the class cache index", t);
        }
    }

    private static boolean pause(long millis) {
        try {
            Thread.sleep(millis);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private boolean usageChanged() {
        Base b = base;
        if (b == null) {
            return false;
        }
        for (int slot = 0; slot < b.capacity(); slot++) {
            if (b.isUsed(slot) && (b.hierarchy != hierarchyHash || b.index.getInt(b.at(slot) + S_LAST_USED) != today
                    || (b.index.get(b.at(slot) + S_FLAGS) & FLAG_HIERARCHY_CHECKED) == 0)) {
                return true;
            }
        }
        return false;
    }

    private record Row(long nameHash, long inputHash, long keyHash, long depsHash, int segment, int outOffset, int outLength, int extraLength,
                       int lastUsed, byte kind, byte reason, byte flags) {}

    private void writeIndex() throws IOException {
        Base old = base;
        long hierarchy = hierarchyHash;
        Map<Integer, Long> segments = new TreeMap<>();
        if (old != null) {
            segments.putAll(old.segmentLengths);
        }
        List<Row> rows = new ArrayList<>(size());
        Map<Long, Fresh> covered = new HashMap<>();
        for (Map.Entry<Long, Fresh> e : fresh.entrySet()) {
            Fresh f = e.getValue();
            int offset = f.outOffset;
            if (offset >= 0) {
                covered.put(e.getKey(), f);
                rows.add(new Row(e.getKey(), f.inputHash, f.keyHash, f.depsHash, newSegment, offset, f.outLength, f.extraLength, today, f.kind,
                        (byte) f.reason, FLAG_HIERARCHY_CHECKED));
            }
        }
        if (!covered.isEmpty()) {
            segments.put(newSegment, Files.size(segmentPath(dir, newSegment)));
        }
        int cutoff = today - PRUNE_DAYS;
        for (int slot = 0; old != null && slot < old.capacity(); slot++) {
            int at = old.at(slot);
            long name = old.index.getLong(at + S_NAME);
            boolean used = old.isUsed(slot);
            int lastUsed = used ? today : old.index.getInt(at + S_LAST_USED);
            if (name == 0 || lastUsed < cutoff || covered.containsKey(name)) {
                continue;
            }
            boolean checked = used || old.hierarchy == hierarchy && (old.index.get(at + S_FLAGS) & FLAG_HIERARCHY_CHECKED) != 0;
            rows.add(new Row(name, old.index.getLong(at + S_INPUT), old.index.getLong(at + S_KEY), old.index.getLong(at + S_DEPS),
                    old.index.getInt(at + S_SEGMENT), old.index.getInt(at + S_OUT), old.index.getInt(at + S_OUT_LEN),
                    old.index.getInt(at + S_EXTRA_LEN), lastUsed, old.index.get(at + S_KIND), old.index.get(at + S_REASON),
                    checked ? FLAG_HIERARCHY_CHECKED : 0));
        }
        int number = old == null ? 0 : old.number;
        for (int n : indexNumbers(dir)) {
            number = Math.max(number, n);
        }
        number++;
        writeIndexFile(dir, number, envHash, hierarchy, segments, rows);
        long live = 0;
        for (Row r : rows) {
            live += r.outLength() + r.extraLength() + 100L;
        }
        long total = 0;
        for (Long length : segments.values()) {
            total += length;
        }
        LOG.info("Class cache index written: {} classes, {} MB live in {} MB of segments", rows.size(), live >> 20, total >> 20);
        if (closed) {
            if (total > (64L << 20) && live * 2 < total) {
                LOG.info("Class cache: most segment bytes are dead; the next start rewrites them");
                Files.writeString(dir.resolve("compact.request"), "1");
            }
            return;
        }
        Object[] opened = openIndex(dir, number);
        if (opened != null) {
            base = (Base) opened[1];
            covered.forEach(fresh::remove);
        }
    }

    private static void writeIndexFile(Path dir, int number, long envHash, long hierarchy, Map<Integer, Long> segments, List<Row> rows) throws IOException {
        int capacity = Integer.highestOneBit(Math.max(64, rows.size()) - 1) << 2;
        int slots0 = HEADER + segments.size() * SEGMENT_ROW;
        long size = (long) slots0 + (long) capacity * SLOT;
        if (size > MAX_FILE) {
            throw new IOException("class cache index too large: " + rows.size() + " classes");
        }
        ByteBuffer out = ByteBuffer.allocate((int) size).order(ByteOrder.LITTLE_ENDIAN);
        out.putInt(0, INDEX_MAGIC).putInt(4, INDEX_FORMAT).putLong(8, envHash).putInt(16, capacity).putInt(20, rows.size())
                .putInt(24, segments.size()).putInt(28, 0).putLong(32, hierarchy);
        int row = 0;
        for (Map.Entry<Integer, Long> e : segments.entrySet()) {
            out.putInt(HEADER + row * SEGMENT_ROW, e.getKey()).putLong(HEADER + row * SEGMENT_ROW + 4, e.getValue());
            row++;
        }
        out.putLong(40, checksum(out, segments.size()));
        int mask = capacity - 1;
        for (Row r : rows) {
            int slot = firstSlot(r.nameHash(), mask);
            while (out.getLong(slots0 + slot * SLOT + S_NAME) != 0) {
                slot = (slot + 1) & mask;
            }
            int at = slots0 + slot * SLOT;
            out.putLong(at + S_NAME, r.nameHash()).putLong(at + S_INPUT, r.inputHash()).putLong(at + S_KEY, r.keyHash()).putLong(at + S_DEPS, r.depsHash())
                    .putInt(at + S_OUT, r.outOffset()).putInt(at + S_OUT_LEN, r.outLength()).putInt(at + S_EXTRA_LEN, r.extraLength())
                    .putInt(at + S_SEGMENT, r.segment()).putInt(at + S_LAST_USED, r.lastUsed()).put(at + S_KIND, r.kind())
                    .put(at + S_REASON, r.reason()).put(at + S_FLAGS, r.flags());
        }
        Path tmp = dir.resolve(String.format("index-%06d.tmp", number));
        try (FileChannel ch = FileChannel.open(tmp, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
            while (out.hasRemaining()) {
                ch.write(out);
            }
        }
        Path target = indexPath(dir, number);
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void compactIfRequested(Path dir) {
        Path request = dir.resolve("compact.request");
        if (!Files.exists(request)) {
            return;
        }
        long start = System.nanoTime();
        try {
            Files.deleteIfExists(request);
            Object[] opened = null;
            for (int n : indexNumbers(dir)) {
                opened = openIndex(dir, n);
                if (opened != null) {
                    break;
                }
            }
            if (opened == null) {
                return;
            }
            Base old = (Base) opened[1];
            int id = 0;
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, "seg-*.bin")) {
                for (Path p : ds) {
                    Integer known = number(p, "seg-");
                    if (known != null) {
                        id = Math.max(id, known + 1);
                    }
                }
            }
            List<Row> rows = new ArrayList<>(old.records);
            Path target = segmentPath(dir, id);
            try (OutputStream out = new java.io.BufferedOutputStream(Files.newOutputStream(target, StandardOpenOption.CREATE_NEW), 1 << 20)) {
                long pos = 0;
                for (int slot = 0; slot < old.capacity(); slot++) {
                    int at = old.at(slot);
                    long name = old.index.getLong(at + S_NAME);
                    if (name == 0) {
                        continue;
                    }
                    int outLength = old.index.getInt(at + S_OUT_LEN);
                    int extraLength = old.index.getInt(at + S_EXTRA_LEN);
                    byte[] record = wholeRecord(old.segments.get(old.index.getInt(at + S_SEGMENT)), old.index.getInt(at + S_OUT), outLength, extraLength);
                    if (record == null) {
                        continue;
                    }
                    if (pos + record.length > MAX_FILE) {
                        throw new IOException("segment full");
                    }
                    out.write(record);
                    rows.add(new Row(name, old.index.getLong(at + S_INPUT), old.index.getLong(at + S_KEY), old.index.getLong(at + S_DEPS), id,
                            (int) pos + record.length - 4 - extraLength - 4 - outLength, outLength, extraLength, old.index.getInt(at + S_LAST_USED),
                            old.index.get(at + S_KIND), old.index.get(at + S_REASON), old.index.get(at + S_FLAGS)));
                    pos += record.length;
                }
            }
            Map<Integer, Long> segments = new TreeMap<>();
            segments.put(id, Files.size(target));
            writeIndexFile(dir, old.number + 1, (Long) opened[0], old.hierarchy, segments, rows);
            unmap(old);
            LOG.info("Class cache compacted: {} records in {} ms", rows.size(), (System.nanoTime() - start) / 1_000_000);
        } catch (Throwable t) {
            LOG.warn("Class cache compaction failed", t);
        }
    }

    private static byte[] wholeRecord(ByteBuffer segment, int outOffset, int outLength, int extraLength) {
        if (segment == null || outOffset < 0) {
            return null;
        }
        ByteBuffer b = segment.duplicate().order(ByteOrder.BIG_ENDIAN);
        long end = (long) outOffset + outLength + 4 + extraLength;
        if (end + 4 > b.capacity()) {
            return null;
        }
        for (int nameLength = 1; nameLength < 4096; nameLength++) {
            int start = outOffset - outOffsetInPayload(nameLength);
            if (start < 8) {
                return null;
            }
            int length = (int) end - start;
            if ((b.getShort(start) & 0xFFFF) == nameLength && b.getInt(start - 8) == RECORD_MAGIC && b.getInt(start - 4) == length) {
                byte[] record = new byte[8 + length + 4];
                b.get(start - 8, record, 0, record.length);
                CRC32C crc = new CRC32C();
                crc.update(record, 8, length);
                return (int) crc.getValue() == b.getInt((int) end) ? record : null;
            }
        }
        return null;
    }
}
