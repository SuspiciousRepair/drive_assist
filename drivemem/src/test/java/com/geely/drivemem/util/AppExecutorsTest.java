package com.geely.drivemem.util;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class AppExecutorsTest {

    @Test
    public void serialExecutorPreservesStrictFifoOrderWithoutOverlap() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            Executor serial = AppExecutors.newSerialExecutor(pool);
            int count = 100;
            CountDownLatch done = new CountDownLatch(count);
            AtomicInteger concurrent = new AtomicInteger();
            AtomicInteger maxConcurrent = new AtomicInteger();
            List<Integer> observed = new ArrayList<>(count);

            for (int i = 0; i < count; i++) {
                final int idx = i;
                serial.execute(() -> {
                    int now = concurrent.incrementAndGet();
                    maxConcurrent.updateAndGet(m -> Math.max(m, now));
                    synchronized (observed) {
                        observed.add(idx);
                    }
                    concurrent.decrementAndGet();
                    done.countDown();
                });
            }

            assertTrue(done.await(10, TimeUnit.SECONDS));
            assertEquals(1, maxConcurrent.get());
            assertEquals(count, observed.size());
            for (int i = 0; i < count; i++) {
                assertEquals(Integer.valueOf(i), observed.get(i));
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void testOverridesSwapAndRestoreExecutors() {
        Executor origIo = AppExecutors.io();
        Executor origNet = AppExecutors.net();
        Executor customIo = Runnable::run;
        Executor customNet = Runnable::run;
        try {
            AppExecutors.setForTesting(customIo, customNet);
            assertSame(customIo, AppExecutors.io());
            assertSame(customNet, AppExecutors.net());
        } finally {
            AppExecutors.resetForTesting();
        }
        assertSame(origIo, AppExecutors.io());
        assertSame(origNet, AppExecutors.net());
    }
}
