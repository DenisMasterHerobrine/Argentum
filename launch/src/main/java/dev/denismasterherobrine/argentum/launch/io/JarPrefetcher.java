package dev.denismasterherobrine.argentum.launch.io;

import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class JarPrefetcher {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/io");
    private static final int BUFFER = 1 << 20;
    private static final long MERGE_GAP = 256 << 10;
    private static final long PROBE_BYTES = 64L << 20;
    private static final double FAST_BYTES_PER_SECOND = 3.0e8;

    private static final LinkedBlockingQueue<Path> QUEUE = new LinkedBlockingQueue<>();
    private static final Set<Path> QUEUED = new HashSet<>();
    private static volatile boolean started;
    private static volatile boolean stopped;

    private JarPrefetcher() {}

    public static void prefetchDirectory(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) {
            return;
        }
        try (Stream<Path> files = Files.list(dir)) {
            prefetch(files.filter(p -> p.getFileName().toString().endsWith(".jar")).sorted().toList());
        } catch (IOException e) {
            LOG.debug("Could not list {}", dir, e);
        }
    }

    public static synchronized void prefetch(Collection<Path> files) {
        if (stopped || !LaunchConfig.get().feature("prefetch_jars")) {
            return;
        }
        for (Path file : files) {
            Path normalized = file.toAbsolutePath().normalize();
            if (QUEUED.add(normalized)) {
                QUEUE.add(normalized);
            }
        }
        if (!started) {
            started = true;
            Thread thread = new Thread(JarPrefetcher::run, "argentum-prefetch");
            thread.setDaemon(true);
            thread.setPriority(Thread.MIN_PRIORITY);
            thread.start();
        }
    }

    private static void run() {
        ByteBuffer buffer = ByteBuffer.allocateDirect(BUFFER);
        long bytes = 0;
        long start = System.nanoTime();
        int files = 0;
        boolean decided = false;
        try {
            Path file;
            while ((file = QUEUE.poll(30, TimeUnit.SECONDS)) != null) {
                bytes += prefetchFile(file, buffer);
                files++;
                if (!decided && bytes >= PROBE_BYTES) {
                    decided = true;
                    double rate = bytes / ((System.nanoTime() - start) / 1e9);
                    if (rate > FAST_BYTES_PER_SECOND) {
                        StartupTimeline.mark(String.format("io.prefetch stopped (%.0f MB/s: cached or fast storage)", rate / 1e6));
                        return;
                    }
                    StartupTimeline.mark(String.format("io.prefetch continues (%.0f MB/s)", rate / 1e6));
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            stopped = true;
            QUEUE.clear();
        }
        StartupTimeline.mark(String.format("io.prefetch done (%d files, %d MB, %d ms)", files, bytes >> 20, (System.nanoTime() - start) / 1_000_000L));
    }

    private static long prefetchFile(Path file, ByteBuffer buffer) {
        try (FileChannel ch = FileChannel.open(file, StandardOpenOption.READ)) {
            long[] ranges = wantedRanges(ch);
            if (ranges == null) {
                return read(ch, 0, ch.size(), buffer);
            }
            long total = 0;
            for (int i = 0; i < ranges.length; i += 2) {
                total += read(ch, ranges[i], ranges[i + 1], buffer);
            }
            return total;
        } catch (IOException e) {
            LOG.debug("Could not prefetch {}", file, e);
            return 0;
        }
    }

    private static long read(FileChannel ch, long from, long to, ByteBuffer buffer) throws IOException {
        long total = 0;
        long pos = from;
        while (pos < to) {
            buffer.clear();
            buffer.limit((int) Math.min(buffer.capacity(), to - pos));
            int n = ch.read(buffer, pos);
            if (n <= 0) {
                break;
            }
            pos += n;
            total += n;
        }
        return total;
    }

    static long[] wantedRanges(FileChannel ch) throws IOException {
        long size = ch.size();
        int tail = (int) Math.min(size, 22 + 65535);
        if (tail < 22) {
            return null;
        }
        ByteBuffer end = ByteBuffer.allocate(tail).order(ByteOrder.LITTLE_ENDIAN);
        readFully(ch, end, size - tail);
        int eocd = -1;
        for (int i = tail - 22; i >= 0; i--) {
            if (end.getInt(i) == 0x06054b50) {
                eocd = i;
                break;
            }
        }
        if (eocd < 0) {
            return null;
        }
        long cenSize = Integer.toUnsignedLong(end.getInt(eocd + 12));
        long cenOffset = Integer.toUnsignedLong(end.getInt(eocd + 16));
        if (cenOffset == 0xFFFFFFFFL || cenSize == 0xFFFFFFFFL || cenOffset + cenSize > size || cenSize > (64 << 20)) {
            return null;
        }
        ByteBuffer cen = ByteBuffer.allocate((int) cenSize).order(ByteOrder.LITTLE_ENDIAN);
        readFully(ch, cen, cenOffset);
        List<long[]> wanted = new ArrayList<>();
        int p = 0;
        while (p + 46 <= cenSize && cen.getInt(p) == 0x02014b50) {
            long compressed = Integer.toUnsignedLong(cen.getInt(p + 20));
            int nameLen = Short.toUnsignedInt(cen.getShort(p + 28));
            int extraLen = Short.toUnsignedInt(cen.getShort(p + 30));
            int commentLen = Short.toUnsignedInt(cen.getShort(p + 32));
            long loc = Integer.toUnsignedLong(cen.getInt(p + 42));
            if (p + 46 + nameLen > cenSize) {
                return null;
            }
            String name = new String(cen.array(), p + 46, nameLen, StandardCharsets.UTF_8);
            if (wanted(name) && compressed != 0xFFFFFFFFL && loc != 0xFFFFFFFFL) {
                wanted.add(new long[] {loc, Math.min(size, loc + 30 + nameLen + 512 + compressed)});
            }
            p += 46 + nameLen + extraLen + commentLen;
        }
        wanted.add(new long[] {cenOffset, size});
        wanted.sort((a, b) -> Long.compare(a[0], b[0]));
        List<Long> merged = new ArrayList<>();
        long curFrom = -1;
        long curTo = -1;
        for (long[] r : wanted) {
            if (curFrom < 0) {
                curFrom = r[0];
                curTo = r[1];
            } else if (r[0] <= curTo + MERGE_GAP) {
                curTo = Math.max(curTo, r[1]);
            } else {
                merged.add(curFrom);
                merged.add(curTo);
                curFrom = r[0];
                curTo = r[1];
            }
        }
        if (curFrom >= 0) {
            merged.add(curFrom);
            merged.add(curTo);
        }
        long[] out = new long[merged.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = merged.get(i);
        }
        return out;
    }

    static boolean wanted(String name) {
        if (name.endsWith("/")) {
            return false;
        }
        if (name.endsWith(".class") || name.startsWith("META-INF/")) {
            return true;
        }
        if (!name.startsWith("assets/")) {
            return name.indexOf('/') < 0;
        }
        if (name.endsWith(".ogg") || name.endsWith(".wav") || name.endsWith(".mp3")) {
            return false;
        }
        int lang = name.indexOf("/lang/");
        return lang < 0 || name.endsWith("/en_us.json") || name.endsWith("/en_us.lang");
    }

    private static void readFully(FileChannel ch, ByteBuffer buffer, long position) throws IOException {
        while (buffer.hasRemaining()) {
            int n = ch.read(buffer, position + buffer.position());
            if (n < 0) {
                throw new IOException("unexpected end of file");
            }
        }
        buffer.flip();
    }

    public static List<Path> regularFiles(Collection<Path> candidates) {
        List<Path> out = new ArrayList<>();
        for (Path p : candidates) {
            if (p != null && p.getFileSystem() == java.nio.file.FileSystems.getDefault() && Files.isRegularFile(p)) {
                out.add(p);
            }
        }
        return out;
    }
}
