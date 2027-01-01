package io.github.sfkamath.jvmhotpath;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

final class FlushExecutor implements AutoCloseable {
  private final ScheduledExecutorService executor;
  private final ScheduledFuture<?> scheduledFlush;

  FlushExecutor(
      int flushInterval, boolean verbose, String outputFile, String sourcePath, Logger logger) {
    if (flushInterval <= 0) {
      executor = null;
      scheduledFlush = null;
      return;
    }
    executor =
        Executors.newSingleThreadScheduledExecutor(runnable -> {
          Thread thread = new Thread(runnable, "JvmHotpath-Flush-Thread");
          thread.setDaemon(true);
          return thread;
        });
    scheduledFlush =
        executor.scheduleAtFixedRate(
            () -> flush(outputFile, sourcePath, verbose, logger),
            flushInterval,
            flushInterval,
            TimeUnit.SECONDS);
  }

  /*
   * Nothing may escape this method. scheduleAtFixedRate suppresses every later execution once a
   * task throws, and the ScheduledFuture is never inspected, so a single transient write failure
   * would silently end live updates for the rest of the JVM. A flush that fails is logged and the
   * next interval tries again.
   */
  private void flush(String outputFile, String sourcePath, boolean verbose, Logger logger) {
    if (verbose) {
      logger.info("[FLUSH] Generating report...");
    }
    try {
      ReportGenerator.generateHtmlReport(outputFile, sourcePath, verbose);
    } catch (Exception e) {
      logger.log(Level.WARNING, "Could not generate periodic report", e);
    }
  }

  @Override
  public void close() {
    if (executor == null) {
      return;
    }
    scheduledFlush.cancel(true);
    executor.shutdownNow();
    Concurrency.awaitUninterruptibly(executor);
  }
}
