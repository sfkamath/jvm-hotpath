package io.github.sfkamath.jvmhotpath.it;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/**
 * Captures a {@code java.util.logging} logger and everything below it. While open, its records no
 * longer reach the parent handlers and so the console; the logger's level is left as it is. {@link
 * #close} restores the handlers.
 */
final class CapturedJulLogs implements AutoCloseable {
  private final Logger logger;
  private final boolean useParentHandlers;
  private final List<LogRecord> records = Collections.synchronizedList(new ArrayList<>());
  private final Handler handler =
      new Handler() {
        @Override
        public void publish(LogRecord record) {
          records.add(record);
        }

        @Override
        public void flush() {}

        @Override
        public void close() {}
      };

  private CapturedJulLogs(String loggerName) {
    logger = Logger.getLogger(loggerName);
    useParentHandlers = logger.getUseParentHandlers();
    logger.addHandler(handler);
    logger.setUseParentHandlers(false);
  }

  /** Captures {@code loggerName} and its children. */
  static CapturedJulLogs of(String loggerName) {
    return new CapturedJulLogs(loggerName);
  }

  List<LogRecord> records() {
    synchronized (records) {
      return List.copyOf(records);
    }
  }

  @Override
  public void close() {
    logger.removeHandler(handler);
    logger.setUseParentHandlers(useParentHandlers);
  }
}
