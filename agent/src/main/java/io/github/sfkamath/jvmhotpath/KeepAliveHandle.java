package io.github.sfkamath.jvmhotpath;

import java.util.concurrent.CountDownLatch;
import java.util.logging.Logger;

/**
 * Keeps the JVM alive after the application's non-daemon threads finish, so the live report server
 * stays inspectable. Parks silently on a latch; released by {@link #close()} at shutdown.
 */
final class KeepAliveHandle implements AutoCloseable {

  private static final Logger LOGGER = Logger.getLogger(KeepAliveHandle.class.getName());
  private static final long JOIN_TIMEOUT_MILLIS = 1_000L;
  static final String THREAD_NAME = "JvmHotpath-KeepAlive";

  private final CountDownLatch stopSignal = new CountDownLatch(1);
  private final Thread thread;

  private KeepAliveHandle(boolean enabled) {
    if (enabled) {
      thread = new Thread(this::awaitStop, THREAD_NAME);
      thread.setDaemon(false);
    } else {
      thread = null;
    }
  }

  /** Starts the keep-alive thread only when {@code enabled}; otherwise returns an inert handle. */
  static KeepAliveHandle start(boolean enabled) {
    KeepAliveHandle handle = new KeepAliveHandle(enabled);
    if (handle.thread != null) {
      handle.thread.start();
    }
    return handle;
  }

  private void awaitStop() {
    try {
      stopSignal.await();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  @Override
  public void close() {
    if (thread == null) {
      return;
    }
    stopSignal.countDown();
    thread.interrupt();
    try {
      thread.join(JOIN_TIMEOUT_MILLIS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    if (thread.isAlive()) {
      LOGGER.warning("Keep-alive thread did not terminate within " + JOIN_TIMEOUT_MILLIS + " ms");
    }
  }
}
