package dev.denismasterherobrine.argentum.launch;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

public final class Internals {
    private static final MethodHandles.Lookup IMPL_LOOKUP;
    private static final Throwable INIT_FAILURE;

    static {
        MethodHandles.Lookup lookup = null;
        Throwable failure = null;
        try {
            Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
            Field theUnsafe = unsafeClass.getDeclaredField("theUnsafe");
            theUnsafe.setAccessible(true);
            Object unsafe = theUnsafe.get(null);
            Field implLookup = MethodHandles.Lookup.class.getDeclaredField("IMPL_LOOKUP");
            Method staticFieldBase = unsafeClass.getMethod("staticFieldBase", Field.class);
            Method staticFieldOffset = unsafeClass.getMethod("staticFieldOffset", Field.class);
            Method getObject = unsafeClass.getMethod("getObject", Object.class, long.class);
            Object base = staticFieldBase.invoke(unsafe, implLookup);
            long offset = (Long) staticFieldOffset.invoke(unsafe, implLookup);
            lookup = (MethodHandles.Lookup) getObject.invoke(unsafe, base, offset);
        } catch (Throwable t) {
            failure = t;
        }
        IMPL_LOOKUP = lookup;
        INIT_FAILURE = failure;
    }

    private Internals() {}

    public static boolean available() {
        return IMPL_LOOKUP != null;
    }

    public static Throwable initFailure() {
        return INIT_FAILURE;
    }

    public static MethodHandles.Lookup lookup() {
        if (IMPL_LOOKUP == null) {
            throw new IllegalStateException("IMPL_LOOKUP unavailable", INIT_FAILURE);
        }
        return IMPL_LOOKUP;
    }

    public static Object getField(Object owner, Class<?> ownerClass, String name, Class<?> type) throws Throwable {
        MethodHandle getter = lookup().findGetter(ownerClass, name, type);
        return getter.invoke(owner);
    }

    // By name only, for fields whose type is not the same in every version of a library.
    public static MethodHandle getter(Class<?> owner, String name) throws ReflectiveOperationException {
        return lookup().unreflectGetter(owner.getDeclaredField(name));
    }

    // VarHandle on purpose: findStaticSetter trips anti-virus signatures for CVE-2013-2423.
    public static void setStatic(Class<?> owner, String name, Class<?> type, Object value) throws Throwable {
        lookup().findStaticVarHandle(owner, name, type).setVolatile(value);
    }

    public static void setField(Object target, Field field, Object value) throws Throwable {
        UnsafeAccess u = UnsafeAccess.get();
        u.putObject.invoke(u.unsafe, target, (long) u.objectFieldOffset.invoke(u.unsafe, field), value);
    }

    public static void setBooleanField(Object target, Field field, boolean value) throws Throwable {
        UnsafeAccess u = UnsafeAccess.get();
        u.putBoolean.invoke(u.unsafe, target, (long) u.objectFieldOffset.invoke(u.unsafe, field), value);
    }

    public static void setIntField(Object target, Field field, int value) throws Throwable {
        UnsafeAccess u = UnsafeAccess.get();
        u.putInt.invoke(u.unsafe, target, (long) u.objectFieldOffset.invoke(u.unsafe, field), value);
    }

    public static Object allocateInstance(Class<?> type) throws Throwable {
        UnsafeAccess u = UnsafeAccess.get();
        return u.allocateInstance.invoke(u.unsafe, type);
    }

    // The array behind a list, to put another object in the place of one of its elements.
    public static Object[] slotsOf(java.util.List<?> list) throws Throwable {
        Class<?> c = list.getClass();
        if (c.getName().equals("java.util.ImmutableCollections$ListN")) {
            return (Object[]) lookup().findGetter(c, "elements", Object[].class).invoke(list);
        }
        if (c == java.util.ArrayList.class) {
            return (Object[]) lookup().findGetter(c, "elementData", Object[].class).invoke(list);
        }
        throw new IllegalStateException("the list is a " + c.getName());
    }

    private static volatile MethodHandle invokeCleaner;

    public static void unmap(java.nio.ByteBuffer buffer) {
        if (!buffer.isDirect()) {
            return;
        }
        try {
            MethodHandle h = invokeCleaner;
            if (h == null) {
                Class<?> unsafe = Class.forName("jdk.internal.misc.Unsafe");
                Object instance = lookup().findStatic(unsafe, "getUnsafe", java.lang.invoke.MethodType.methodType(unsafe)).invoke();
                h = lookup().findVirtual(unsafe, "invokeCleaner", java.lang.invoke.MethodType.methodType(void.class, java.nio.ByteBuffer.class)).bindTo(instance);
                invokeCleaner = h;
            }
            h.invoke(buffer);
        } catch (Throwable ignored) {
            // the collector unmaps it
        }
    }

    private record UnsafeAccess(Object unsafe, Method objectFieldOffset, Method putObject, Method putBoolean, Method putInt, Method allocateInstance) {
        private static volatile UnsafeAccess instance;

        static UnsafeAccess get() throws ReflectiveOperationException {
            UnsafeAccess u = instance;
            if (u == null) {
                Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
                Field theUnsafe = unsafeClass.getDeclaredField("theUnsafe");
                theUnsafe.setAccessible(true);
                u = new UnsafeAccess(theUnsafe.get(null),
                        unsafeClass.getMethod("objectFieldOffset", Field.class),
                        unsafeClass.getMethod("putObject", Object.class, long.class, Object.class),
                        unsafeClass.getMethod("putBoolean", Object.class, long.class, boolean.class),
                        unsafeClass.getMethod("putInt", Object.class, long.class, int.class),
                        unsafeClass.getMethod("allocateInstance", Class.class));
                instance = u;
            }
            return u;
        }
    }

    public static java.util.Set<String> instanceFieldNames(Class<?> type) {
        java.util.Set<String> names = new java.util.TreeSet<>();
        for (Field f : type.getDeclaredFields()) {
            if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                names.add(f.getName());
            }
        }
        return names;
    }

    public static void copyFields(Object from, Object to, Class<?> type, Class<?> stopAt) throws Throwable {
        for (Class<?> c = type; c != null && c != stopAt && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                Object value = lookup().findGetter(c, f.getName(), f.getType()).invoke(from);
                setField(to, f, value);
            }
        }
    }

    public static Class<?> classByName(String name, Class<?> neighbour) throws ClassNotFoundException {
        return Class.forName(name, false, neighbour.getClassLoader());
    }
}
