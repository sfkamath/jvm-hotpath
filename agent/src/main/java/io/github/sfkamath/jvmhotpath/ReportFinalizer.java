package io.github.sfkamath.jvmhotpath;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.logging.Level;
import java.util.logging.Logger;

final class ReportFinalizer implements AutoCloseable {
  private static final Logger LOGGER = Logger.getLogger(ReportFinalizer.class.getName());

  private final String outputFile;
  private final String sourcePath;
  private final boolean verbose;

  ReportFinalizer(String outputFile, String sourcePath, boolean verbose) {
    this.outputFile = outputFile;
    this.sourcePath = sourcePath;
    this.verbose = verbose;
  }

  /*
   * Unlike the startup render, a failure here is rethrown: the final report is the artifact the
   * run exists to produce, and a silent loss of it looks identical to a run that recorded nothing.
   * The hook thread only prints an uncaught throwable to stderr, so log it first to keep the
   * failure in the same place as every other agent diagnostic.
   */
  @Override
  public void close() {
    try {
      /*
       * Force the render: the HTML is otherwise written once per JVM, so a run with a flush
       * interval leaves the page carrying the FIRST flush's counts while everything recorded
       * afterward — including shutdown-time work — never makes it onto the page.
       */
      ReportGenerator.generateHtmlReport(outputFile, sourcePath, verbose, true, true);
    } catch (IOException e) {
      LOGGER.log(Level.SEVERE, "Could not generate report during shutdown", e);
      throw new UncheckedIOException("Could not generate report during shutdown", e);
    } catch (RuntimeException e) {
      LOGGER.log(Level.SEVERE, "Could not generate report during shutdown", e);
      throw e;
    }
  }
}
