package io.github.sfkamath.jvmhotpath;

import io.github.sfkamath.jvmhotpath.report.ReportPayload;
import io.github.sfkamath.jvmhotpath.server.HotpathServer;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;
import java.util.zip.GZIPOutputStream;

/** Atomically publishes report files, renders HTML and copies viewer resources. */
final class ReportOutput {
  private static final Logger LOGGER = Logger.getLogger(ReportGenerator.class.getName());
  private static final AtomicBoolean REPORT_LOCATION_LOGGED = new AtomicBoolean(false);

  /**
   * Replaces a snapshot through a same-directory temporary file and atomic move when supported.
   *
   * @param target final snapshot path
   * @param content complete replacement content
   * @throws IOException when the temporary or final file cannot be written
   */
  static void atomicWrite(Path target, String content) throws IOException {
    Path parent = target.getParent();
    Path directory = parent == null ? Path.of(".") : parent;
    Files.createDirectories(directory);
    Path fileName = target.getFileName();
    String prefix = fileName == null ? "report" : fileName.toString();
    Path temporary = Files.createTempFile(directory, prefix, ".tmp");
    try {
      Files.writeString(temporary, content);
      try {
        Files.move(
            temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      } catch (AtomicMoveNotSupportedException ignored) {
        Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
      }
    } finally {
      Files.deleteIfExists(temporary);
    }
  }

  /**
   * Appends one newline-terminated record so that the journal only ever holds whole records: a
   * failed write is rolled back, and a tail left by a writer that died mid-append is cut before the
   * next one. Callers serialize writers.
   */
  static void appendRecord(Path journal, String record) throws IOException {
    try (FileChannel channel = openJournal(journal)) {
      long end = truncateToLastRecord(channel);
      ByteBuffer bytes = ByteBuffer.wrap((record + "\n").getBytes(StandardCharsets.UTF_8));
      try {
        while (bytes.hasRemaining()) {
          channel.write(bytes, end + bytes.position());
        }
      } catch (IOException e) {
        channel.truncate(end);
        throw e;
      }
    }
  }

  /** Cuts a partly written record off the end of the journal. Callers serialize writers. */
  static void discardTornRecord(Path journal) throws IOException {
    try (FileChannel channel = openJournal(journal)) {
      truncateToLastRecord(channel);
    }
  }

  private static FileChannel openJournal(Path journal) throws IOException {
    return FileChannel.open(
        journal, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
  }

  /**
   * Truncates after the last newline, reading backwards a block at a time, and returns the size.
   */
  private static long truncateToLastRecord(FileChannel channel) throws IOException {
    ByteBuffer block = ByteBuffer.allocate(8192);
    long blockEnd = channel.size();
    while (blockEnd > 0) {
      long blockStart = Math.max(0, blockEnd - block.capacity());
      block.clear();
      block.limit((int) (blockEnd - blockStart));
      while (block.hasRemaining()) {
        if (channel.read(block, blockStart + block.position()) < 0) {
          throw new EOFException("Journal shrank while being read");
        }
      }
      for (int i = block.limit() - 1; i >= 0; i--) {
        if (block.get(i) == '\n') {
          channel.truncate(blockStart + i + 1);
          return blockStart + i + 1;
        }
      }
      blockEnd = blockStart;
    }
    channel.truncate(0);
    return 0;
  }

  /** Atomically renders the self-contained HTML snapshot and its companion static assets. */
  static void renderReport(ReportPayload payload, ReportPaths paths) throws IOException {
    String template = loadTemplate();
    if (template == null) {
      throw new IOException("Missing resource: report-template.html");
    }

    String jsonData = ReportJson.encodeSnapshot(payload);

    ByteArrayOutputStream baos = new ByteArrayOutputStream();
    try (GZIPOutputStream gzip = new GZIPOutputStream(baos)) {
      gzip.write(jsonData.getBytes(StandardCharsets.UTF_8));
    }
    String compressedData = Base64.getEncoder().encodeToString(baos.toByteArray());

    // Inject data and report file names
    String finalHtml =
        template
            .replace("/*DATA_MARKER*/ []", "\"" + compressedData + "\"")
            .replace("/*GENERATED_AT*/ 0", String.valueOf(payload.generatedAt))
            .replace("/*JSON_FILE*/", paths.jsonFileName)
            .replace("/*JSONP_FILE*/", paths.jsonpFileName)
            .replace("/*SERVER_ORIGIN*/", serverOrigin());

    atomicWrite(paths.htmlPath, finalHtml);
    if (REPORT_LOCATION_LOGGED.compareAndSet(false, true)) {
      LOGGER.info("Report written to: " + toFileUri(paths.htmlPath));
    }

    copyResource(paths.outputDir, "/io/github/sfkamath/jvmhotpath/report-app.js", "report-app.js");
    copyResource(paths.outputDir, "/io/github/sfkamath/jvmhotpath/favicon.png", "favicon.png");
  }

  /**
   * Logs each published page and data file with its size and gzip size, so payload growth shows in
   * the build log. Logged only when the pages are rendered, not on every live flush.
   */
  static void logSizes(ReportPaths paths) throws IOException {
    StringBuilder line = new StringBuilder("Report sizes (bytes, gzip):");
    for (Path file : List.of(paths.htmlPath, paths.jsonPath, paths.jsonpPath)) {
      if (!Files.exists(file)) {
        continue;
      }
      byte[] content = Files.readAllBytes(file);
      ByteArrayOutputStream compressed = new ByteArrayOutputStream();
      try (GZIPOutputStream gzip = new GZIPOutputStream(compressed)) {
        gzip.write(content);
      }
      line.append(' ')
          .append(file.getFileName())
          .append(' ')
          .append(content.length)
          .append(", ")
          .append(compressed.size())
          .append(';');
    }
    LOGGER.info(line.substring(0, line.length() - 1));
  }

  private static String loadTemplate() throws IOException {
    try (InputStream is = ReportGenerator.class.getResourceAsStream("report-template.html")) {
      if (is == null) {
        return null;
      }
      return new String(is.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  /**
   * Loopback origin of this run's server, or an empty string when no server was started.
   *
   * <p>Written into the page rather than derived from {@code window.location}: the report is
   * usually opened from disk, and a relative URL would then resolve to the file system or to
   * whatever unrelated server happens to be hosting the directory.
   */
  private static String serverOrigin() {
    int port = HotpathServer.getPort();
    return port > 0 ? "http://127.0.0.1:" + port : "";
  }

  private static void copyResource(Path targetDir, String resourceName, String fileName)
      throws IOException {
    try (InputStream is = ReportGenerator.class.getResourceAsStream(resourceName)) {
      if (is == null) {
        throw new IOException("Missing resource: " + resourceName);
      }
      Path dest = targetDir.resolve(fileName);
      Files.createDirectories(targetDir);
      try (OutputStream os =
          Files.newOutputStream(
              dest, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING)) {
        is.transferTo(os);
      }
    }
  }

  private static String toFileUri(Path path) {
    return path.toAbsolutePath().normalize().toUri().toString();
  }

  static void resetReportLocationLogForTests() {
    REPORT_LOCATION_LOGGED.set(false);
  }

  private ReportOutput() {}
}
