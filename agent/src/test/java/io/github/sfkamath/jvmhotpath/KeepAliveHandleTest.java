package io.github.sfkamath.jvmhotpath;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.junit.jupiter.api.Test;

class KeepAliveHandleTest {

  @Test
  void disabledHandleStartsNoThread() {
    try (KeepAliveHandle handle = KeepAliveHandle.start(false)) {
      assertFalse(findKeepAliveThread().isPresent());
    }
  }

  @Test
  void enabledHandlePinsJvmWithOneNonDaemonThreadAndReleasesOnClose() {
    try (KeepAliveHandle handle = KeepAliveHandle.start(true)) {
      Thread thread = findKeepAliveThread().orElseThrow();
      assertTrue(thread.isAlive());
      assertFalse(thread.isDaemon(), "keep-alive must pin the JVM");
    }
    assertFalse(findKeepAliveThread().isPresent(), "close() must terminate the thread");
  }

  @Test
  void closeIsIdempotent() {
    KeepAliveHandle handle = KeepAliveHandle.start(true);
    handle.close();
    assertDoesNotThrow(handle::close);
    assertFalse(findKeepAliveThread().isPresent());
  }

  private static Optional<Thread> findKeepAliveThread() {
    return Thread.getAllStackTraces().keySet().stream()
        .filter(thread -> KeepAliveHandle.THREAD_NAME.equals(thread.getName()))
        .findFirst();
  }
}
