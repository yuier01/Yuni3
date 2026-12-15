package com.yuier.yuni.runtime.module;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkTrackerTest {

    @Test
    void tracksLeasesAndReleasesEachOnlyOnce() throws Exception {
        WorkTracker tracker = new WorkTracker();
        WorkTracker.WorkRegistration first = tracker.enter();
        WorkTracker.WorkRegistration second = tracker.enter();
        assertEquals(2, tracker.inFlight());

        first.close();
        first.close();
        assertEquals(1, tracker.inFlight());
        second.close();
        second.close();
        assertEquals(0, tracker.inFlight());
        assertTrue(tracker.awaitZero(Duration.ZERO));
    }

    @Test
    void awaitingZeroWakesWhenTheLastLeaseCompletes() throws Exception {
        WorkTracker tracker = new WorkTracker();
        WorkTracker.WorkRegistration first = tracker.enter();
        WorkTracker.WorkRegistration second = tracker.enter();
        CountDownLatch entered = new CountDownLatch(1);
        ExecutorService waiter = Executors.newSingleThreadExecutor();
        try {
            Future<Boolean> result = waiter.submit(() -> {
                entered.countDown();
                return tracker.awaitZero(Duration.ofSeconds(3));
            });
            assertTrue(entered.await(1, TimeUnit.SECONDS));
            Thread.sleep(20);
            assertFalse(result.isDone());
            first.close();
            Thread.sleep(20);
            assertFalse(result.isDone(), "还有一项工作未完成");
            second.close();
            assertTrue(result.get(1, TimeUnit.SECONDS));
        } finally {
            first.close();
            second.close();
            waiter.shutdownNow();
        }
    }

    @Test
    void reportsTimeoutWithoutChangingTheInFlightCount() {
        WorkTracker tracker = new WorkTracker();
        WorkTracker.WorkRegistration running = tracker.enter();
        try {
            assertFalse(tracker.awaitZero(Duration.ofMillis(30)));
            assertEquals(1, tracker.inFlight());
        } finally {
            running.close();
        }
        assertEquals(0, tracker.inFlight());
        assertThrows(IllegalArgumentException.class, () -> tracker.awaitZero(Duration.ofMillis(-1)));
    }
}
