package io.github.sfkamath.jvmhotpath;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/**
 * What one line hit costs, for the store as it is, as it was before it used {@link LongAdder}, and
 * for a slot per line, which would need different woven code. Not a test: run its {@code main} on a
 * quiet machine. Each figure is the median nanoseconds a thread spends per hit.
 *
 * <p>Every design runs in its own JVM. Sharing one made the same code on the same map read anywhere
 * from 12 to 48 ns.
 */
public final class LineHitBenchmark {
  private static final int CLASSES = 2_000;
  private static final int LINES = 8;
  private static final int FIRST_LINE = 200;
  private static final int LAST_LINE = 264;
  private static final int BATCH = 20_000;
  private static final int ROUNDS = 7;
  private static final long ROUND_NANOS = 80_000_000L;
  private static final String HOT = "com.example.orders.OrderService1000";

  private static final Map<String, Map<Integer, AtomicLong>> ATOMICS = new ConcurrentHashMap<>();
  private static final LongAdder[] SLOTS = new LongAdder[LAST_LINE];

  private enum Design {
    STORE {
      @Override
      void record(String className, int line) {
        ExecutionCountStore.recordExecution(className, line);
      }
    },
    SHARED_ATOMIC_LONG {
      @Override
      void record(String className, int line) {
        ATOMICS
            .computeIfAbsent(className, key -> new ConcurrentHashMap<>())
            .computeIfAbsent(line, key -> new AtomicLong())
            .incrementAndGet();
      }
    },
    SLOT_PER_LINE {
      @Override
      void record(String className, int line) {
        SLOTS[line].increment();
      }
    };

    abstract void record(String className, int line);
  }

  @FunctionalInterface
  private interface Hit {
    void record(int line);
  }

  public static void main(String[] args) throws IOException, InterruptedException {
    if (args.length > 0) {
      measure(Design.valueOf(args[0]));
      return;
    }
    System.out.printf("%-20s %8s %14s %14s%n", "design", "threads", "same lines", "own lines");
    for (Design design : Design.values()) {
      new ProcessBuilder(
              Path.of(System.getProperty("java.home"), "bin", "java").toString(),
              "-cp",
              System.getProperty("java.class.path"),
              LineHitBenchmark.class.getName(),
              design.name())
          .inheritIO()
          .start()
          .waitFor();
    }
  }

  private static void measure(Design design) throws InterruptedException {
    Arrays.setAll(SLOTS, index -> new LongAdder());
    for (int i = 0; i < CLASSES; i++) {
      for (int line = FIRST_LINE; line < LAST_LINE; line++) {
        design.record("com.example.orders.OrderService" + i, line);
      }
    }
    for (int threads : new int[] {1, 4, 8}) {
      Hit hit = line -> design.record(HOT, line);
      double own = median(threads, hit, true);
      double same = median(threads, hit, false);
      System.out.printf("%-20s %8d %11.1f ns %11.1f ns%n", design, threads, same, own);
    }
  }

  private static double median(int threads, Hit hit, boolean ownLines) throws InterruptedException {
    double[] rounds = new double[ROUNDS];
    for (int warmup = 0; warmup < 3; warmup++) round(threads, hit, ownLines);
    for (int i = 0; i < ROUNDS; i++) rounds[i] = round(threads, hit, ownLines);
    Arrays.sort(rounds);
    return rounds[ROUNDS / 2];
  }

  /** Average nanoseconds per hit over all threads for one fixed period. */
  private static double round(int threads, Hit hit, boolean ownLines) throws InterruptedException {
    CountDownLatch start = new CountDownLatch(1);
    long[] nanos = new long[threads];
    long[] hits = new long[threads];
    Thread[] workers = new Thread[threads];
    for (int i = 0; i < threads; i++) {
      int worker = i;
      int first = FIRST_LINE + (ownLines ? i * LINES : 0);
      workers[i] =
          new Thread(() -> {
            try {
              start.await();
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
              return;
            }
            long began = System.nanoTime();
            long done = 0;
            while (System.nanoTime() - began < ROUND_NANOS) {
              for (int n = 0; n < BATCH; n++) hit.record(first + (n & (LINES - 1)));
              done += BATCH;
            }
            nanos[worker] = System.nanoTime() - began;
            hits[worker] = done;
          });
      workers[i].start();
    }
    start.countDown();
    for (Thread worker : workers) worker.join();
    return (double) Arrays.stream(nanos).sum() / Arrays.stream(hits).sum();
  }

  private LineHitBenchmark() {}
}
