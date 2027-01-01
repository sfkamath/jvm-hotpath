package io.github.sfkamath.jvmhotpath;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

final class Concurrency {
  private Concurrency() {}

  static void awaitUninterruptibly(ExecutorService executor) {
    boolean interrupted = false;
    while (true) {
      try {
        if (executor.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS)) {
          break;
        }
      } catch (InterruptedException e) {
        interrupted = true;
      }
    }
    if (interrupted) {
      Thread.currentThread().interrupt();
    }
  }
}
