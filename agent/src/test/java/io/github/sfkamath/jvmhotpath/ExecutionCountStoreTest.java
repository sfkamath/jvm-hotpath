package io.github.sfkamath.jvmhotpath;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ExecutionCountStoreTest {

  @BeforeEach
  void setUp() {
    ExecutionCountStore.reset();
  }

  @Test
  void testRecordAndGetCount() {
    ExecutionCountStore.recordExecution("com.example.Test", 10);
    ExecutionCountStore.recordExecution("com.example.Test", 10);
    ExecutionCountStore.recordExecution("com.example.Test", 20);

    assertEquals(2, ExecutionCountStore.getCount("com.example.Test", 10));
    assertEquals(1, ExecutionCountStore.getCount("com.example.Test", 20));
    assertEquals(0, ExecutionCountStore.getCount("com.example.Test", 30));
    assertEquals(0, ExecutionCountStore.getCount("NonExistent", 10));
  }

  @Test
  void testGetAllCountersSnapshot() {
    ExecutionCountStore.recordExecution("A", 1);
    ExecutionCountStore.recordExecution("B", 2);

    Map<String, Map<Integer, Long>> snapshot = ExecutionCountStore.getAllCountersSnapshot();
    assertEquals(2, snapshot.size());
    assertEquals(1L, snapshot.get("A").get(1));
    assertEquals(1L, snapshot.get("B").get(2));

    // Verify it's a deep copy (modifying snapshot shouldn't affect store)
    snapshot.get("A").put(1, 100L);
    assertEquals(1, ExecutionCountStore.getCount("A", 1));
  }

  @Test
  void testReset() {
    ExecutionCountStore.recordExecution("A", 1);
    ExecutionCountStore.reset();
    assertEquals(0, ExecutionCountStore.getCount("A", 1));
    assertTrue(ExecutionCountStore.getAllCountersSnapshot().isEmpty());
  }

  @Test
  void testThreadSafety() throws Exception {
    int threads = 10;
    int incrementsPerThread = 1000;
    ExecutorService executor = Executors.newFixedThreadPool(threads);
    CountDownLatch latch = new CountDownLatch(threads);
    List<Future<?>> tasks = new ArrayList<>();

    try {
      for (int i = 0; i < threads; i++) {
        tasks.add(
            executor.submit(() -> {
              try {
                for (int j = 0; j < incrementsPerThread; j++) {
                  ExecutionCountStore.recordExecution("ThreadSafeTest", 1);
                }
              } finally {
                latch.countDown();
              }
            }));
      }

      assertTrue(latch.await(5, TimeUnit.SECONDS));
      for (Future<?> task : tasks) {
        task.get();
      }
    } finally {
      executor.shutdownNow();
    }

    assertEquals(
        threads * (long) incrementsPerThread, ExecutionCountStore.getCount("ThreadSafeTest", 1));
  }

  @Test
  void testSeedCounts() {
    ExecutionCountStore.recordChecksum("Test", "CRC123");
    boolean seeded = ExecutionCountStore.seedCounts("Test", "CRC123", Map.of(10, 5L));

    assertTrue(seeded);
    assertEquals(5, ExecutionCountStore.getCount("Test", 10));

    // Test additive seeding
    ExecutionCountStore.seedCounts("Test", "CRC123", Map.of(10, 2L));
    assertEquals(7, ExecutionCountStore.getCount("Test", 10));
  }

  @Test
  void testSeedCountsWithDrift() {
    ExecutionCountStore.recordChecksum("Test", "NEW_CRC");

    // Attempt to seed with an old CRC
    boolean seeded = ExecutionCountStore.seedCounts("Test", "OLD_CRC", Map.of(10, 5L));

    assertFalse(seeded, "Should ignore counts from drifting source");
    assertEquals(0, ExecutionCountStore.getCount("Test", 10));
  }

  @Test
  void testSeedCountsWithoutExistingChecksum() {
    // If we haven't scanned the source yet, we accept the seed (we'll validate it later when
    // scanning)
    boolean seeded = ExecutionCountStore.seedCounts("Unknown", "SOME_CRC", Map.of(1, 10L));
    assertTrue(seeded);
    assertEquals(10, ExecutionCountStore.getCount("Unknown", 1));
  }
}
