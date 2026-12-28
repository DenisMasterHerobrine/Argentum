package dev.denismasterherobrine.argentum.launch.cache;

import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import dev.denismasterherobrine.argentum.launch.gate.MixinSession;
import dev.denismasterherobrine.argentum.launch.index.ClassHierarchy;
import dev.denismasterherobrine.argentum.launch.index.ScanIndexer;
import dev.denismasterherobrine.argentum.launch.loader.LoaderBackend;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public abstract class ClassCache {
    protected static final Logger LOG = LoggerFactory.getLogger("argentum/cache");
    protected static final int FORMAT = 3;

    private static volatile ClassCache instance;

    protected final ClassCacheStore store;
    protected final MixinCacheSupport mixin;
    protected final boolean verify;
    protected volatile boolean active = true;

    private final AtomicLong hits = new AtomicLong();
    private final AtomicLong stored = new AtomicLong();
    private final AtomicLong mixinHits = new AtomicLong();
    private final AtomicLong recordsReplayed = new AtomicLong();
    private final Map<String, AtomicLong> uncacheableNanos = new java.util.concurrent.ConcurrentHashMap<>();
    private static final ThreadLocal<Long> lastTransformNanos = ThreadLocal.withInitial(() -> 0L);

    private void notKept(String why, String name) {
        uncacheable.computeIfAbsent(why, k -> new AtomicLong()).incrementAndGet();
        uncacheableNanos.computeIfAbsent(why, k -> new AtomicLong()).addAndGet(lastTransformNanos.get());
        slow(name, why, lastTransformNanos.get());
    }

    private record Slow(String name, String why, long nanos) {}

    private final java.util.PriorityQueue<Slow> slowest = new java.util.PriorityQueue<>(java.util.Comparator.comparingLong(Slow::nanos));

    private void slow(String name, String why, long nanos) {
        if (nanos < 3_000_000L) {
            return;
        }
        synchronized (slowest) {
            slowest.add(new Slow(name, why, nanos));
            if (slowest.size() > 16) {
                slowest.poll();
            }
        }
    }
    private final AtomicLong missNanos = new AtomicLong();
    private final AtomicLong missInputChanged = new AtomicLong();
    private final AtomicLong missKeyChanged = new AtomicLong();

    private final AtomicLong bytesHits = new AtomicLong();
    private final AtomicLong verifyChecked = new AtomicLong();
    private final Map<String, AtomicLong> uncacheable = new ConcurrentHashMap<>();
    private final Map<String, Long> hierarchyHashes = new ConcurrentHashMap<>(1 << 16);
    private final long loadNanos;
    private final int initialSize;

    protected static final int COMPUTING_FRAMES = 2;

    protected static int reasonId(String reason) {
        return switch (reason) {
            case "classloading" -> 0;
            case "mixin" -> 1;
            case "computing_frames" -> COMPUTING_FRAMES;
            default -> -1;
        };
    }

    protected static final class Plan {
        public Plan() {}

        public long key;
        public boolean mixinClaims;
        public boolean duringMixin;
        public boolean unchangedOnly;
        public String unchangedMarker;
        public boolean jasione;
        public boolean silicium;
        public List<Object> mixins;
        public List<MixinCacheSupport.Recorder> recorders = List.of();
        public String why;
        // A preloading thread is loading the class: what involves Mixin has to wait until it is not.
        public boolean outside;
        // It is not now: the class is served if it is kept, and never made.
        public boolean ahead;
        // Whatever the loader's part needs again when the class is served.
        public Object owner;
    }

    protected ClassCache(ClassCacheStore store, long loadNanos, MixinCacheSupport mixin, boolean verify) {
        this.store = store;
        this.initialSize = store.size();
        this.loadNanos = loadNanos;
        this.mixin = mixin;
        this.verify = verify;
    }

    protected static boolean installed() {
        return instance != null;
    }

    protected static MixinCacheSupport mixinSupport(LaunchConfig config) {
        if (config.feature("class_cache_mixin")) {
            try {
                return new MixinCacheSupport();
            } catch (Throwable t) {
                LOG.info("Class cache keeps no classes that mixins change: Mixin internals differ ({})", t.toString());
            }
        }
        return null;
    }

    protected void started(long start) {
        instance = this;
        StartupTimeline.addSection(this::report);
        StartupTimeline.onFinish(() -> {
            hierarchyKnown();
            store.flush(false, 30_000);
        });
        Runtime.getRuntime().addShutdownHook(new Thread(() -> store.flush(true, 15_000), "argentum-class-cache-shutdown"));
        StartupTimeline.mark(String.format(Locale.ROOT, "class_cache.open (%d classes, %d MB, %d ms)", store.size(),
                store.loadedBytes() >> 20, (System.nanoTime() - start) / 1_000_000));
    }

    protected static long mixinProperties(long h) {
        for (String prop : new java.util.TreeSet<>(System.getProperties().stringPropertyNames())) {
            if (prop.startsWith("mixin.")) {
                h = ClassBytes.mixStrong(h, prop + "=" + System.getProperty(prop));
            }
        }
        return h;
    }

    // The class as the loader makes it.
    protected interface Original {
        byte[] transform();
    }

    // What only one loader's plugins need repeated; stored with the class.
    protected byte[] ownReplayData(Plan plan, byte[] out) {
        return null;
    }

    // Null: the class cannot be kept.
    protected List<String> holders(Plan plan, byte[] out) {
        return List.of();
    }

    protected boolean replayOwn(Plan plan, Type type, byte[] out, Extra extra, boolean changed) throws Throwable {
        return extra.silicium() == null && extra.enums().isEmpty();
    }

    protected void served(Plan plan, Type type, boolean changed) throws Throwable {}

    protected byte[] adjusted(String internal, int reasonId, byte[] out) {
        return out;
    }

    // Null: the loader's own way, because the cache has just been switched off.
    // again: the same for a plan with ahead set.
    protected byte[] cached(byte[] input, String name, String reason, int reasonId, Type type, Plan plan, Original original, Supplier<byte[]> again) {
        if (plan.outside) {
            return ClassPreloader.madeOutside(reasonId + name, input, again);
        }
        String internal = type.getInternalName();
        if (plan.why != null) {
            uncacheable.computeIfAbsent(plan.why, k -> new AtomicLong()).incrementAndGet();
            leaveToOthers(plan, name);
            long t0 = System.nanoTime();
            byte[] out = original.transform();
            long spent = System.nanoTime() - t0;
            uncacheableNanos.computeIfAbsent(plan.why, k -> new AtomicLong()).addAndGet(spent);
            slow(name, plan.why, spent);
            return adjusted(internal, reasonId, out);
        }
        long inputHash;
        try {
            inputHash = ClassBytes.hash(input);
            plan.key = ClassBytes.mix(ClassBytes.mix(plan.key, reasonId), 0x5bd1e995L);
            ClassCacheStore.Entry e = store.get(name, reasonId);
            if (e != null && e.inputHash == inputHash && e.keyHash == plan.key && !verify) {
                byte[] out = serve(e, input, plan, type, reason);
                if (out != null) {
                    return out;
                }
            } else if (e != null && !e.ofThisLaunch() && !verify) {
                if (e.inputHash != inputHash) {
                    missInputChanged.incrementAndGet();
                } else {
                    long n = missKeyChanged.incrementAndGet();
                    if (n <= 10) {
                        LOG.debug("Class cache: {} was kept under another key (mixins: {})", name, plan.mixins == null ? "-" : plan.mixins.size());
                    }
                }
            }
        } catch (Throwable t) {
            disable(t);
            leaveToOthers(plan, name);
            return null;
        }
        if (verify || plan.mixinClaims) {
            leaveToOthers(plan, name);
        }
        long t0 = System.nanoTime();
        byte[] out = original.transform();
        long spent = System.nanoTime() - t0;
        missNanos.addAndGet(spent);
        out = adjusted(internal, reasonId, out);
        try {
            lastTransformNanos.set(spent);
            record(plan, name, reasonId, input, inputHash, out);
        } catch (Throwable t) {
            disable(t);
        }
        return out;
    }

    protected static void declineOnPreloader(String name) {
        if (ClassPreloader.loading() && !LoaderBackend.get().mixinUntargeted(name)) {
            throw ClassPreloader.Declined.INSTANCE;
        }
    }

    private static void leaveToOthers(Plan plan, String name) {
        if (plan.ahead) {
            throw ClassPreloader.Declined.INSTANCE;
        }
        declineOnPreloader(name);
    }

    protected Plan withMixins(Plan plan, String internal, String dotted, long key) throws Throwable {
        if (plan.mixinClaims) {
            if (ClassPreloader.loading()) {
                plan.outside = true;
                return plan;
            }
            if (mixin == null) {
                plan.why = "mixin (class_cache_mixin off)";
                return plan;
            }
            if (!mixin.settled()) {
                if (!LoaderBackend.get().mixinHeldByCurrentThread() || !mixin.passesUntouched(dotted)) {
                    plan.why = "mixin (configs not prepared yet)";
                    return plan;
                }
                plan.duringMixin = true;
                plan.key = ClassBytes.mix(key, 0x6D6978696EL);
                return plan;
            }
            if (!mixin.extensionsKnown()) {
                plan.why = "mixin extension " + mixin.blockingExtension();
                return plan;
            }
            if (!ScanIndexer.complete()) {
                plan.why = "mixin (scan index not complete)";
                return plan;
            }
            List<Object> mixins = mixin.mixinsFor(dotted);
            if (mixins == null) {
                plan.why = "mixin (no processor)";
                return plan;
            }
            if (mixin.nestHost(dotted)) {
                plan.why = "mixin (nest host of inner classes of mixins)";
                return plan;
            }
            if (!mixins.isEmpty() && mixin.extensionExcludes(internal)) {
                plan.why = "mixin (an extension acts on this class beyond it)";
                return plan;
            }
            MixinCacheSupport.ZERO_REASON.remove();
            long mk = mixins.isEmpty() ? 7 : mixin.key(internal, mixins);
            if (mk == 0) {
                String reason = MixinCacheSupport.ZERO_REASON.get();
                plan.why = "mixin: " + (reason != null ? reason : "config plugin or unknown mixin jar");
                return plan;
            }
            plan.mixins = mixins;
            plan.recorders = mixins.isEmpty() ? List.of() : mixin.recorders(mixins);
            key = ClassBytes.mix(key, mk);
        }
        plan.key = key;
        return plan;
    }

    private byte[] serve(ClassCacheStore.Entry e, byte[] input, Plan plan, Type type, String reason) throws Throwable {
        byte[] out;
        if (e.kind == ClassCacheStore.UNCHANGED) {
            out = input;
        } else {
            if (!ScanIndexer.complete()) {
                return null;
            }
            hierarchyKnown();
            out = store.output(e);
            if (out == null || !e.hierarchyChecked && e.depsHash != dependencies(out)) {
                return null;
            }
        }
        Extra extra = e.kind == ClassCacheStore.BYTES ? Extra.read(store.extra(e)) : Extra.NONE;
        if (extra == null) {
            return null;
        }
        if (e.kind == ClassCacheStore.BYTES && !recordsMatch(plan.recorders, extra.records())) {
            return null;
        }
        if (plan.mixinClaims) {
            if (e.kind == ClassCacheStore.BYTES && !plan.duringMixin) {
                if (!mixin.ensureLocalRefs(out)) {
                    return null;
                }
                if (plan.mixins != null && !plan.mixins.isEmpty()) {
                    if (!extra.renames().isEmpty() && !MixinSession.pinned()
                            || !mixin.replay(type.getClassName(), input, out, plan.mixins, extra.renames())) {
                        return null;
                    }
                    mixinHits.incrementAndGet();
                }
            }
            if ("classloading".equals(reason)) {
                LoaderBackend.get().mixinLoaded(type, reason);
            }
        }
        if (!replayOwn(plan, type, out, extra, e.kind == ClassCacheStore.BYTES)) {
            return null;
        }
        // Last: nothing after this may send the class back through the pipeline.
        for (int i = 0; i < extra.records().size(); i++) {
            if (!plan.recorders.get(i).replay(type.getInternalName(), extra.records().get(i).data())) {
                LOG.warn("Class cache: {} could not repeat its record of {}; the class is transformed again", plan.recorders.get(i).name, type.getClassName());
                return null;
            }
            recordsReplayed.incrementAndGet();
        }
        served(plan, type, e.kind == ClassCacheStore.BYTES);
        store.touch(e);
        hits.incrementAndGet();
        if (e.kind == ClassCacheStore.BYTES) {
            bytesHits.incrementAndGet();
        }
        return out;
    }

    private void record(Plan plan, String name, int reasonId, byte[] input, long inputHash, byte[] out) throws Throwable {
        if (out == null) {
            return;
        }
        boolean unchanged = out == input || Arrays.equals(out, input);
        List<MixinCacheSupport.Rename> renames = List.of();
        if (verify) {
            checkAgainstStore(plan, name, reasonId, input, inputHash, out, unchanged);
        }
        if (plan.mixinClaims && !plan.duringMixin && (plan.mixins == null || plan.mixins.isEmpty())) {
            // Depends on which classes were transformed before it: never kept.
            notKept("mixin (claimed without a mixin of its own)", name);
            return;
        }
        if (!unchanged) {
            if (plan.unchangedOnly && (plan.unchangedMarker == null || refersTo(out, plan.unchangedMarker))) {
                notKept("rewritten by " + plan.unchangedMarker, name);
                return;
            }
            if (!ScanIndexer.complete()) {
                notKept("scan index not complete", name);
                return;
            }
            if (plan.mixinClaims) {
                String generated = generatedReference(out);
                if (generated != null) {
                    notKept("mixin (refers to " + generated + ")", name);
                    return;
                }
            }
            if (plan.mixinClaims && hasSessionNames(out)) {
                if (!MixinSession.pinned()) {
                    notKept("mixin (session-specific member names)", name);
                    return;
                }
                renames = plan.mixins == null ? List.of() : mixin.renames(plan.mixins, SESSION_NAME);
            }
        }
        List<String> enums = unchanged ? List.of() : holders(plan, out);
        if (enums == null) {
            notKept("rewritten by jasione (holders unknown)", name);
            return;
        }
        List<Record> records = List.of();
        if (!plan.recorders.isEmpty()) {
            records = new ArrayList<>(plan.recorders.size());
            for (MixinCacheSupport.Recorder r : plan.recorders) {
                byte[] data = r.record(name.replace('.', '/'));
                if (data == null || unchanged && data.length > 0) {
                    notKept("mixin (config plugin " + r.name + " has no record of the class)", name);
                    return;
                }
                records.add(new Record(r.name, data));
            }
        }
        long deps = unchanged ? 0 : dependencies(out);
        if (deps == -1) {
            return;
        }
        byte[] extra = unchanged ? new byte[0] : Extra.write(ownReplayData(plan, out), renames, enums, records);
        store.put(new ClassCacheStore.Pending(name, reasonId, inputHash, plan.key, deps,
                unchanged ? ClassCacheStore.UNCHANGED : ClassCacheStore.BYTES, unchanged ? null : out, extra));
        stored.incrementAndGet();
    }

    private static boolean refersTo(byte[] out, String packagePrefix) {
        List<String> refs = ClassBytes.classReferences(out);
        if (refs == null) {
            return true;
        }
        for (String r : refs) {
            if (r.startsWith(packagePrefix)) {
                return true;
            }
        }
        return false;
    }

    protected record Record(String recorder, byte[] data) {}

    private static boolean recordsMatch(List<MixinCacheSupport.Recorder> recorders, List<Record> records) {
        if (recorders.size() != records.size()) {
            return false;
        }
        for (int i = 0; i < records.size(); i++) {
            if (!recorders.get(i).name.equals(records.get(i).recorder())) {
                return false;
            }
        }
        return true;
    }

    protected record Extra(byte[] silicium, List<MixinCacheSupport.Rename> renames, List<String> enums, List<Record> records) {
        static final Extra NONE = new Extra(null, List.of(), List.of(), List.of());

        static byte[] write(byte[] silicium, List<MixinCacheSupport.Rename> renames, List<String> enums, List<Record> records) throws java.io.IOException {
            if (silicium == null && renames.isEmpty() && enums.isEmpty() && records.isEmpty()) {
                return new byte[0];
            }
            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
            java.io.DataOutputStream out = new java.io.DataOutputStream(bytes);
            out.writeByte(silicium == null ? 0 : silicium.length);
            if (silicium != null) {
                out.write(silicium);
            }
            out.writeShort(renames.size());
            for (MixinCacheSupport.Rename r : renames) {
                out.writeUTF(r.mixin());
                out.writeUTF(r.name());
                out.writeUTF(r.desc());
                out.writeUTF(r.newName());
            }
            out.writeShort(enums.size());
            for (String e : enums) {
                out.writeUTF(e);
            }
            if (!records.isEmpty()) {
                out.writeShort(records.size());
                for (Record r : records) {
                    out.writeUTF(r.recorder());
                    out.writeInt(r.data().length);
                    out.write(r.data());
                }
            }
            return bytes.toByteArray();
        }

        static Extra read(byte[] data) {
            if (data == null) {
                return null;
            }
            if (data.length == 0) {
                return NONE;
            }
            try (java.io.DataInputStream in = new java.io.DataInputStream(new java.io.ByteArrayInputStream(data))) {
                byte[] silicium = new byte[in.readUnsignedByte()];
                in.readFully(silicium);
                int n = in.readUnsignedShort();
                List<MixinCacheSupport.Rename> renames = new ArrayList<>(n);
                for (int i = 0; i < n; i++) {
                    renames.add(new MixinCacheSupport.Rename(in.readUTF(), in.readUTF(), in.readUTF(), in.readUTF()));
                }
                int holders = in.readUnsignedShort();
                List<String> enums = new ArrayList<>(holders);
                for (int i = 0; i < holders; i++) {
                    enums.add(in.readUTF());
                }
                List<Record> records = List.of();
                if (in.available() > 0) {
                    int count = in.readUnsignedShort();
                    records = new ArrayList<>(count);
                    for (int i = 0; i < count; i++) {
                        String recorder = in.readUTF();
                        byte[] record = new byte[in.readInt()];
                        in.readFully(record);
                        records.add(new Record(recorder, record));
                    }
                }
                return new Extra(silicium.length == 0 ? null : silicium, renames, enums, records);
            } catch (java.io.IOException e) {
                return null;
            }
        }
    }

    private volatile boolean hierarchyTold;

    private void hierarchyKnown() {
        if (!hierarchyTold && ScanIndexer.complete()) {
            store.hierarchy(ClassHierarchy.fingerprint());
            hierarchyTold = true;
        }
    }

    private void checkAgainstStore(Plan plan, String name, int reasonId, byte[] input, long inputHash, byte[] out, boolean unchanged) {
        ClassCacheStore.Entry e = store.get(name, reasonId);
        if (e == null || e.ofThisLaunch() || e.inputHash != inputHash || e.keyHash != plan.key) {
            return;
        }
        verifyChecked.incrementAndGet();
        byte[] cached = e.kind == ClassCacheStore.UNCHANGED ? input : store.output(e);
        boolean same = cached != null && (unchanged ? e.kind == ClassCacheStore.UNCHANGED
                : (e.kind == ClassCacheStore.BYTES && (Arrays.equals(cached, out) || plan.mixinClaims && MixinNames.equivalent(cached, out))));
        if (!same) {
            StartupTimeline.VERIFY_MISMATCHES.incrementAndGet();
            LOG.error("VERIFY MISMATCH: class cache entry of {} ({}) differs from a fresh transformation: {}", name, ClassCacheStore.REASONS[reasonId],
                    cached == null ? "entry unreadable" : MixinNames.firstDifference(cached, unchanged ? input : out));
            return;
        }
        if (e.kind == ClassCacheStore.BYTES && !plan.recorders.isEmpty()) {
            try {
                Extra extra = Extra.read(store.extra(e));
                boolean sameRecords = extra != null && recordsMatch(plan.recorders, extra.records());
                for (int i = 0; sameRecords && i < plan.recorders.size(); i++) {
                    sameRecords = Arrays.equals(plan.recorders.get(i).record(name.replace('.', '/')), extra.records().get(i).data());
                }
                if (!sameRecords) {
                    StartupTimeline.VERIFY_MISMATCHES.incrementAndGet();
                    LOG.error("VERIFY MISMATCH: config plugin records kept with {} ({}) differ from what a fresh transformation found", name,
                            ClassCacheStore.REASONS[reasonId]);
                }
            } catch (Throwable t) {
                StartupTimeline.VERIFY_MISMATCHES.incrementAndGet();
                LOG.error("VERIFY MISMATCH: config plugin records of {} could not be compared", name, t);
            }
        }
    }

    static boolean warm() {
        ClassCache c = instance;
        return c != null && c.initialSize > 0;
    }

    private static final java.util.regex.Pattern SESSION_NAME = java.util.regex.Pattern.compile("(^(md|fd)[0-9a-f]{6}\\$)|(\\$md\\$[0-9a-f]{6}\\$)|(\\$fd\\$[0-9a-f]{6}\\$)");

    private static boolean hasSessionNames(byte[] out) {
        boolean[] found = new boolean[1];
        new ClassReader(out).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public org.objectweb.asm.FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
                if (SESSION_NAME.matcher(name).find()) {
                    found[0] = true;
                }
                return null;
            }

            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                if (SESSION_NAME.matcher(name).find()) {
                    found[0] = true;
                }
                return null;
            }
        }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return found[0];
    }

    private static String generatedReference(byte[] out) {
        List<String> refs = ClassBytes.classReferences(out);
        if (refs == null) {
            return "unreadable constant pool";
        }
        for (String r : refs) {
            if (r.startsWith("org/spongepowered/asm/synthetic/")) {
                return "Mixin synthetic class";
            }
            if (r.contains("/mixinextras/") && r.contains("/generated/")) {
                if (MixinCacheSupport.localRefType(r) != null) {
                    continue;
                }
                return "MixinExtras generated class";
            }
            int dollar = r.lastIndexOf('$');
            if (dollar > 0 && r.length() - dollar - 1 == 32 && isHex(r, dollar + 1)) {
                return "inner class with a random name";
            }
        }
        return null;
    }

    private static boolean isHex(String s, int from) {
        for (int i = from; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!(c >= '0' && c <= '9' || c >= 'a' && c <= 'f')) {
                return false;
            }
        }
        return true;
    }

    private long dependencies(byte[] out) {
        List<String> refs = ClassBytes.classReferences(out);
        if (refs == null) {
            return -1;
        }
        long h = 0x3C6EF372FE94F82BL;
        for (String r : refs) {
            if (r.startsWith("java/") || r.startsWith("javax/") || r.startsWith("jdk/") || r.startsWith("sun/")) {
                continue;
            }
            h = ClassBytes.mix(h, hierarchyHash(r));
        }
        return h == -1 ? -2 : h;
    }

    private long hierarchyHash(String name) {
        Long known = hierarchyHashes.get(name);
        if (known != null) {
            return known;
        }
        long h = ClassBytes.mixStrong(0x243F6A8885A308D3L, name);
        java.util.ArrayDeque<String> work = new java.util.ArrayDeque<>();
        Set<String> seen = new java.util.HashSet<>();
        work.add(name);
        while (!work.isEmpty()) {
            String n = work.poll();
            if (!seen.add(n)) {
                continue;
            }
            for (String s : ClassHierarchy.supertypesOrEmpty(n)) {
                h = ClassBytes.mixStrong(h, s);
                work.add(s);
            }
            h = ClassBytes.mix(h, 0xA5A5A5A5L);
        }
        hierarchyHashes.put(name, h);
        return h;
    }

    protected void disable(Throwable t) {
        if (active) {
            active = false;
            LOG.warn("Class cache disabled for this launch", t);
        }
    }

    private String report() {
        StringBuilder sb = new StringBuilder("Class cache\n");
        StartupTimeline.row(sb, "classes taken from the cache", hits.get());
        StartupTimeline.row(sb, "...of them changed by the pipeline", bytesHits.get());
        StartupTimeline.row(sb, "...of them changed by mixins", mixinHits.get());
        StartupTimeline.row(sb, "config plugin records repeated", recordsReplayed.get());
        StartupTimeline.row(sb, "misses: class bytes changed", missInputChanged.get());
        StartupTimeline.row(sb, "misses: kept under another key", missKeyChanged.get());
        StartupTimeline.row(sb, "classes transformed and kept", stored.get());
        StartupTimeline.row(sb, "classes in the cache at start", initialSize);
        if (mixin != null) {
            StartupTimeline.row(sb, "key parts of every mixin target", mixin.commonKeyParts());
        }
        StartupTimeline.row(sb, "cache opened in (ms)", loadNanos / 1_000_000);
        if (verify) {
            StartupTimeline.row(sb, "entries checked (verify)", verifyChecked.get());
        }
        StartupTimeline.row(sb, "time transforming misses (ms)", missNanos.get() / 1_000_000L);
        uncacheable.entrySet().stream().sorted((a, b) -> Long.compare(b.getValue().get(), a.getValue().get())).limit(14)
                .forEach(e -> {
                    AtomicLong nanos = uncacheableNanos.get(e.getKey());
                    StartupTimeline.row(sb, "not kept: " + shorten(e.getKey()), e.getValue().get() + " / "
                            + (nanos == null ? 0 : nanos.get() / 1_000_000L) + " ms");
                });
        synchronized (slowest) {
            slowest.stream().sorted(java.util.Comparator.comparingLong(Slow::nanos).reversed())
                    .forEach(s -> StartupTimeline.row(sb, "slow: " + shorten(s.name()), s.nanos() / 1_000_000L + " ms, " + shorten(s.why())));
        }
        return sb.toString();
    }

    private static String shorten(String s) {
        return s.length() <= 38 ? s : "..." + s.substring(s.length() - 35);
    }
}
