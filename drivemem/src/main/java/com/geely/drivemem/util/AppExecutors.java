package com.geely.drivemem.util;

import android.util.Log;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Shared bounded daemon executors for background I/O and network sync,
 * replacing ad-hoc per-class single-thread executors.
 */
public final class AppExecutors {
    private static final ExecutorService DEFAULT_IO = newPool("app-io", 2);
    private static final ExecutorService DEFAULT_NET = newPool("app-net", 2);

    private static volatile Executor ioOverride;
    private static volatile Executor netOverride;

    private AppExecutors() {}

    public static Executor io() {
        Executor override = ioOverride;
        return override != null ? override : DEFAULT_IO;
    }

    public static Executor net() {
        Executor override = netOverride;
        return override != null ? override : DEFAULT_NET;
    }

    /** Executes {@code r} on the shared I/O pool with exception isolation. */
    public static void runIo(Runnable r) {
        runSafely(io(), "io", r);
    }

    /** Executes {@code r} on the shared network pool with exception isolation. */
    public static void runNet(Runnable r) {
        runSafely(net(), "net", r);
    }

    /** Creates a strict FIFO serial executor backed by {@code backing}. */
    public static Executor newSerialExecutor(Executor backing) {
        return new SerialExecutor(backing != null ? backing : io());
    }

    public static void setForTesting(Executor io, Executor net) {
        ioOverride = io;
        netOverride = net;
    }

    public static void resetForTesting() {
        ioOverride = null;
        netOverride = null;
    }

    private static void runSafely(Executor exec, String label, Runnable r) {
        if (r == null) {
            return;
        }
        exec.execute(() -> {
            try {
                r.run();
            } catch (Throwable t) {
                Log.w("AppExecutors", label + " task failed: " + t);
            }
        });
    }

    private static ExecutorService newPool(String prefix, int size) {
        final AtomicInteger idx = new AtomicInteger(1);
        return Executors.newFixedThreadPool(size, r -> {
            Thread t = new Thread(r, prefix + "-" + idx.getAndIncrement());
            t.setDaemon(true);
            return t;
        });
    }

    private static final class SerialExecutor implements Executor {
        private final Executor backing;
        private final Deque<Runnable> tasks = new ArrayDeque<>();
        private Runnable active;

        SerialExecutor(Executor backing) {
            this.backing = backing;
        }

        @Override
        public synchronized void execute(Runnable command) {
            if (command == null) {
                return;
            }
            tasks.offer(() -> {
                try {
                    command.run();
                } finally {
                    scheduleNext();
                }
            });
            if (active == null) {
                scheduleNext();
            }
        }

        private synchronized void scheduleNext() {
            active = tasks.poll();
            if (active != null) {
                backing.execute(active);
            }
        }
    }
}
