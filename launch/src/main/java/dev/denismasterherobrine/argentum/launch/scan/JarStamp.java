package dev.denismasterherobrine.argentum.launch.scan;

import dev.denismasterherobrine.argentum.launch.loader.LoaderBackend;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.CRC32;
import java.util.zip.CRC32C;

public final class JarStamp {
    private static final int END = 0x06054b50;
    private static final int END_SIZE = 22;
    private static final int MAX_COMMENT = 0xFFFF;
    private static final Map<Path, Long> CONTENT = new ConcurrentHashMap<>();

    private static final java.util.regex.Pattern OF_THIS_LAUNCH = java.util.regex.Pattern.compile("^\\d+_\\d{10,}_(?=.)");

    private JarStamp() {}

    public static String stablePath(Path jar) {
        Path path = jar.toAbsolutePath().normalize();
        Path name = path.getFileName();
        String stable = name == null ? null : OF_THIS_LAUNCH.matcher(name.toString()).replaceFirst("*_");
        return stable == null || stable.equals(name.toString()) ? path.toString() : path.getParent() + java.io.File.separator + stable;
    }

    public static long of(Path jar, BasicFileAttributes attributes) {
        long time = attributes.lastModifiedTime().toMillis();
        try {
            if (!attributes.isRegularFile() || jar.toAbsolutePath().normalize().startsWith(LoaderBackend.get().gameDir().toAbsolutePath().normalize())) {
                return time;
            }
            return CONTENT.computeIfAbsent(jar, j -> {
                try {
                    long content = centralDirectory(j);
                    return content == 0 ? time : content;
                } catch (IOException e) {
                    return time;
                }
            });
        } catch (RuntimeException e) {
            return time;
        }
    }

    static long centralDirectory(Path jar) throws IOException {
        try (FileChannel channel = FileChannel.open(jar, StandardOpenOption.READ)) {
            long size = channel.size();
            ByteBuffer tail = read(channel, Math.max(0, size - END_SIZE - MAX_COMMENT), (int) Math.min(size, END_SIZE + MAX_COMMENT));
            for (int i = tail.limit() - END_SIZE; i >= 0; i--) {
                if (tail.getInt(i) == END && i + END_SIZE + (tail.getShort(i + 20) & 0xFFFF) == tail.limit()) {
                    long length = tail.getInt(i + 12) & 0xFFFFFFFFL;
                    long offset = tail.getInt(i + 16) & 0xFFFFFFFFL;
                    if (length == 0xFFFFFFFFL || offset == 0xFFFFFFFFL || length == 0 || length > 64L << 20 || offset + length > size) {
                        return 0;
                    }
                    byte[] directory = read(channel, offset, (int) length).array();
                    CRC32 a = new CRC32();
                    a.update(directory);
                    CRC32C b = new CRC32C();
                    b.update(directory);
                    long hash = a.getValue() << 32 ^ b.getValue();
                    return hash == 0 ? 1 : hash;
                }
            }
            return 0;
        }
    }

    private static ByteBuffer read(FileChannel channel, long at, int length) throws IOException {
        ByteBuffer buffer = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN);
        while (buffer.hasRemaining()) {
            int n = channel.read(buffer, at + buffer.position());
            if (n < 0) {
                throw new IOException("ends early");
            }
        }
        return buffer.flip();
    }
}
