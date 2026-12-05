package com.geely.drivemem.ui;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Collection;
import java.util.Map;

/** One number for all the data in an object: every field, and the fields of
 * the objects it holds. Two loads of the same data give the same number, so
 * a screen can tell "nothing changed" and leave its views alone.
 *
 * It reads the fields by reflection, so a field added to a data class later
 * counts without a change here. A transient field does not count. A type from the platform (java.*, android.*)
 * counts by its own hashCode. */
final class Fingerprint {
    private static final int MAX_DEPTH = 12;

    private Fingerprint() {}

    static long of(Object... parts) { return ofSkipping(null, parts); }

    /** The same, but the object skip does not count, wherever it is held:
     * for the fingerprint of an object without one of its lists. */
    static long ofSkipping(Object skip, Object... parts) {
        long h = 0x9E3779B97F4A7C15L;
        for (Object p : parts) h = mix(h, hash(p, 0, skip));
        return h;
    }

    private static long mix(long h, long v) {
        h ^= v;
        h *= 0xFF51AFD7ED558CCDL;
        return h ^ (h >>> 33);
    }

    private static long hash(Object o, int depth, Object skip) {
        if (o == null) return 0x51;
        if (o == skip) return 0x57;
        if (depth > MAX_DEPTH) return 0x52;
        if (o instanceof Double) return Double.doubleToLongBits((Double) o);
        if (o instanceof Float) return Float.floatToIntBits((Float) o);
        if (o instanceof Number) return ((Number) o).longValue();
        if (o instanceof Boolean) return (Boolean) o ? 0x53 : 0x54;
        if (o instanceof CharSequence) return o.toString().hashCode();
        if (o instanceof Enum) return ((Enum<?>) o).name().hashCode();
        Class<?> k = o.getClass();
        if (k.isArray()) {
            int n = Array.getLength(o);
            long h = n;
            for (int i = 0; i < n; i++) h = mix(h, hash(Array.get(o, i), depth + 1, skip));
            return h;
        }
        if (o instanceof Collection) {
            long h = 0x55;
            for (Object e : (Collection<?>) o) h = mix(h, hash(e, depth + 1, skip));
            return h;
        }
        if (o instanceof Map) {
            long h = 0x56;   // order of the keys does not count
            for (Map.Entry<?, ?> e : ((Map<?, ?>) o).entrySet()) {
                h += mix(hash(e.getKey(), depth + 1, skip), hash(e.getValue(), depth + 1, skip));
            }
            return h;
        }
        String name = k.getName();
        if (name.startsWith("java.") || name.startsWith("android.")) return o.hashCode();
        long h = name.hashCode();
        for (Class<?> c = k; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                int m = f.getModifiers();
                if (Modifier.isStatic(m) || Modifier.isTransient(m) || f.isSynthetic()) continue;
                try {
                    f.setAccessible(true);
                    h = mix(h, hash(f.get(o), depth + 1, skip));
                } catch (Throwable t) {
                    h = mix(h, System.identityHashCode(o));   // cannot read: counts as changed
                }
            }
        }
        return h;
    }
}
