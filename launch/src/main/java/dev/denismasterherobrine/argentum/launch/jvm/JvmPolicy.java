package dev.denismasterherobrine.argentum.launch.jvm;

import com.sun.management.HotSpotDiagnosticMXBean;
import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class JvmPolicy {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/launch");
    private static final String DYNAMIC = "UseDynamicNumberOfCompilerThreads";
    private static final List<String> THRESHOLDS = List.of("Tier4InvocationThreshold", "Tier4MinInvocationThreshold", "Tier4CompileThreshold", "Tier4BackEdgeThreshold");
    private static final List<String> DELAYS = List.of("Tier3DelayOn", "Tier3DelayOff");
    private static final String METASPACE = "MetaspaceSize";
    private static final long METASPACE_WHILE_LOADING = 1L << 30;
    private static final boolean FREEZE = Boolean.parseBoolean(System.getProperty("argentum.jit.freeze", "true"));
    private static final long FACTOR = Long.getLong("argentum.jit.factor", 4);
    private static final boolean TIER2 = Boolean.parseBoolean(System.getProperty("argentum.jit.tier2", "true"));
    private static final long LIMIT_MS = 180_000;

    private record Flag(String name, boolean bool, long normal, long changed, boolean untilLoaded, long address) {}

    private static final Object LOCK = new Object();
    private static final List<Flag> CHANGED = new ArrayList<>();
    private static Memory memory;
    private static boolean constructed;
    private static boolean over;

    private JvmPolicy() {}

    public static void lighten(LaunchConfig config) {
        boolean jit = config.feature("light_jit_while_loading") && Runtime.getRuntime().availableProcessors() >= 6;
        boolean metaspace = config.feature("large_metaspace_threshold");
        if (config.disabled || !jit && !metaspace || !Internals.available()) {
            return;
        }
        Thread t = new Thread(() -> run(jit, metaspace), "argentum-jvm-policy");
        t.setDaemon(true);
        t.start();
    }

    private static void run(boolean jit, boolean metaspace) {
        try {
            HotSpotDiagnosticMXBean jvm = ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class);
            if (jvm == null || !"64".equals(System.getProperty("sun.arch.data.model"))) {
                return;
            }
            List<Flag> wanted = new ArrayList<>();
            if (jit && usualCompilers(jvm)) {
                if (FREEZE) {
                    wanted.add(new Flag(DYNAMIC, true, 1, 0, true, 0));
                }
                if (FACTOR > 1) {
                    for (String name : THRESHOLDS) {
                        long normal = number(jvm, name);
                        wanted.add(new Flag(name, false, normal, Math.min(normal * FACTOR, 1_000_000_000L), false, 0));
                    }
                }
                if (TIER2) {
                    for (String name : DELAYS) {
                        wanted.add(new Flag(name, false, number(jvm, name), -1, false, 0));
                    }
                }
            }
            if (metaspace && origin(jvm, "MaxMetaspaceSize").equals("DEFAULT")) {
                wanted.add(new Flag(METASPACE, false, number(jvm, METASPACE), METASPACE_WHILE_LOADING, true, 0));
            }
            wanted.removeIf(f -> !origin(jvm, f.name()).equals("DEFAULT") && !(f.name().equals(METASPACE) && origin(jvm, METASPACE).equals("ERGONOMIC")));
            wanted.removeIf(f -> f.name().equals(METASPACE) && f.normal() >= f.changed());
            if (wanted.isEmpty()) {
                return;
            }
            Memory m = new Memory();
            Map<String, Long> addresses = flagAddresses(m, wanted.stream().map(Flag::name).toList());
            List<Flag> flags = new ArrayList<>();
            for (Flag f : wanted) {
                Long address = addresses.get(f.name());
                long reported = f.bool() ? Boolean.parseBoolean(jvm.getVMOption(f.name()).getValue()) ? 1 : 0 : f.normal();
                long found = address == null ? Long.MIN_VALUE : f.bool() ? m.getByte(address) : m.getLong(address);
                if (address == null || found != f.normal() || reported != f.normal() || f.normal() < 0) {
                    LOG.info("The JVM's policies are left alone ({} not found as expected)", f.name());
                    return;
                }
                flags.add(new Flag(f.name(), f.bool(), f.normal(), f.changed(), f.untilLoaded(), address));
            }
            synchronized (LOCK) {
                if (over) {
                    return;
                }
                memory = m;
                for (Flag f : flags) {
                    if (!constructed || f.untilLoaded()) {
                        CHANGED.add(f);
                        put(f, f.changed());
                    }
                }
                for (Flag f : CHANGED) {
                    String now = jvm.getVMOption(f.name()).getValue();
                    if (!now.equals(f.bool() ? "false" : Long.toString(f.changed()))) {
                        LOG.info("The JVM's policies are left alone ({} did not change)", f.name());
                        restore(true);
                        return;
                    }
                }
                StartupTimeline.mark("jvm.policy_while_loading (" + CHANGED.size() + " flags)");
                long end = System.currentTimeMillis() + LIMIT_MS;
                long left;
                while (!over && (left = end - System.currentTimeMillis()) > 0) {
                    LOCK.wait(left);
                }
                restore(true);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Throwable t) {
            LOG.info("The JVM's policies are left alone ({})", t.toString());
        }
    }

    private static void put(Flag f, long value) throws Throwable {
        if (f.bool()) {
            memory.putByte(f.address(), (byte) value);
        } else {
            memory.putLong(f.address(), value);
        }
    }

    public static void modsConstructed() {
        synchronized (LOCK) {
            constructed = true;
            restore(false);
        }
    }

    public static void loaded() {
        synchronized (LOCK) {
            over = true;
            restore(true);
            LOCK.notifyAll();
        }
    }

    private static void restore(boolean all) {
        try {
            int before = CHANGED.size();
            for (Flag f : List.copyOf(CHANGED)) {
                if (all || !f.untilLoaded()) {
                    put(f, f.normal());
                    CHANGED.remove(f);
                }
            }
            if (before != CHANGED.size()) {
                StartupTimeline.mark(CHANGED.isEmpty() ? "jvm.policy_usual" : "jvm.policy_while_loading (" + CHANGED.size() + " flags left)");
            }
        } catch (Throwable t) {
            LOG.warn("The JVM's policies could not be restored", t);
        }
    }

    private static String origin(HotSpotDiagnosticMXBean jvm, String flag) {
        return jvm.getVMOption(flag).getOrigin().name();
    }

    private static long number(HotSpotDiagnosticMXBean jvm, String flag) {
        return Long.parseLong(jvm.getVMOption(flag).getValue());
    }

    private static boolean usualCompilers(HotSpotDiagnosticMXBean jvm) {
        for (String name : List.of("TieredCompilation", "TieredStopAtLevel", "CICompilerCount")) {
            String origin = origin(jvm, name);
            if (!origin.equals("DEFAULT") && !origin.equals("ERGONOMIC")) {
                return false;
            }
        }
        if (!"true".equals(jvm.getVMOption("TieredCompilation").getValue()) || number(jvm, "TieredStopAtLevel") != 4) {
            return false;
        }
        try {
            return !"true".equals(jvm.getVMOption("UseJVMCICompiler").getValue());
        } catch (IllegalArgumentException e) {
            return true;
        }
    }

    private static Map<String, Long> flagAddresses(Memory m, List<String> names) throws Throwable {
        long flagSize = 0;
        long types = m.getLong(m.symbol("gHotSpotVMTypes"));
        long typeName = m.getLong(m.symbol("gHotSpotVMTypeEntryTypeNameOffset"));
        long typeSize = m.getLong(m.symbol("gHotSpotVMTypeEntrySizeOffset"));
        long typeStride = m.getLong(m.symbol("gHotSpotVMTypeEntryArrayStride"));
        for (long e = types; ; e += typeStride) {
            String name = m.string(m.getLong(e + typeName));
            if (name == null) {
                break;
            }
            if (name.equals("JVMFlag")) {
                flagSize = m.getLong(e + typeSize);
                break;
            }
        }
        long fields = m.getLong(m.symbol("gHotSpotVMStructs"));
        long fieldType = m.getLong(m.symbol("gHotSpotVMStructEntryTypeNameOffset"));
        long fieldName = m.getLong(m.symbol("gHotSpotVMStructEntryFieldNameOffset"));
        long fieldOffset = m.getLong(m.symbol("gHotSpotVMStructEntryOffsetOffset"));
        long fieldAddress = m.getLong(m.symbol("gHotSpotVMStructEntryAddressOffset"));
        long fieldStride = m.getLong(m.symbol("gHotSpotVMStructEntryArrayStride"));
        long flags = 0;
        long count = 0;
        long nameOffset = -1;
        long addressOffset = -1;
        for (long e = fields; ; e += fieldStride) {
            String type = m.string(m.getLong(e + fieldType));
            if (type == null) {
                break;
            }
            if (!type.equals("JVMFlag")) {
                continue;
            }
            switch (String.valueOf(m.string(m.getLong(e + fieldName)))) {
                case "flags" -> flags = m.getLong(m.getLong(e + fieldAddress));
                case "numFlags" -> count = m.getLong(m.getLong(e + fieldAddress));
                case "_name" -> nameOffset = m.getLong(e + fieldOffset);
                case "_addr" -> addressOffset = m.getLong(e + fieldOffset);
                default -> { }
            }
        }
        if (flagSize <= 0 || flagSize > 256 || flags == 0 || count <= 0 || count > 10_000 || nameOffset < 0 || nameOffset >= flagSize || addressOffset < 0
                || addressOffset >= flagSize) {
            throw new IllegalStateException("flag table not as expected");
        }
        Map<String, Long> addresses = new LinkedHashMap<>();
        for (long i = 0; i < count; i++) {
            long flag = flags + i * flagSize;
            String name = m.string(m.getLong(flag + nameOffset));
            if (name != null && names.contains(name)) {
                addresses.put(name, m.getLong(flag + addressOffset));
            }
        }
        return addresses;
    }
}
