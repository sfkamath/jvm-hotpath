package io.github.sfkamath.jvmhotpath;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.sfkamath.jvmhotpath.report.FileData;
import io.github.sfkamath.jvmhotpath.report.MeasurementData;
import io.github.sfkamath.jvmhotpath.report.ReportPayload;
import io.github.sfkamath.jvmhotpath.server.HotpathServer;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class ReportGeneratorTest {

  @BeforeEach
  void resetGlobals() {
    ExecutionCountStore.reset();
    ReportGenerator.resetForTests();
  }

  @Test
  void testCollectDataWithMultipleRoots() throws IOException {
    Path root1 = Files.createTempDirectory("root1");
    Path root2 = Files.createTempDirectory("root2");

    try {
      Path file1 = root1.resolve("com/example/File1.java");
      Files.createDirectories(file1.getParent());
      Files.writeString(file1, "package com.example; public class File1 {}");

      Path file2 = root2.resolve("org/test/File2.java");
      Files.createDirectories(file2.getParent());
      Files.writeString(file2, "package org.test; public class File2 {}");

      ExecutionCountStore.recordExecution("com.example.File1", 10);

      String sourcePath =
          root1.toAbsolutePath().toString()
              + File.pathSeparator
              + root2.toAbsolutePath().toString();
      List<FileData> data = ReportGenerator.collectData(sourcePath, false);

      assertEquals(2, data.size());

      FileData fd1 =
          data.stream()
              .filter(f -> "com/example/File1.java".equals(f.getPath()))
              .findFirst()
              .orElseThrow();
      assertEquals(1L, fd1.getCounts().get(10));
      assertTrue(
          fd1.getProject().startsWith("root1"),
          "Project name should start with root1, but was: " + fd1.getProject());

      FileData fd2 =
          data.stream()
              .filter(f -> "org/test/File2.java".equals(f.getPath()))
              .findFirst()
              .orElseThrow();
      assertTrue(fd2.getCounts().isEmpty());
      assertTrue(
          fd2.getProject().startsWith("root2"),
          "Project name should start with root2, but was: " + fd2.getProject());

    } finally {
      deleteRecursive(root1.toFile());
      deleteRecursive(root2.toFile());
    }
  }

  @Test
  void testAbsoluteNormalizationDeduplication() throws IOException {
    Path root = Files.createTempDirectory("dedupe");
    try {
      Path file = root.resolve("com/Main.java");
      Files.createDirectories(file.getParent());
      Files.writeString(file, "content");

      String path1 = root.toAbsolutePath().toString();
      String path2 = root.toAbsolutePath().toString() + "/./";

      List<FileData> data = ReportGenerator.collectData(path1 + File.pathSeparator + path2, false);
      assertEquals(1, data.size());
    } finally {
      deleteRecursive(root.toFile());
    }
  }

  @Test
  void testGenerateHtmlReport() throws IOException {
    Path outputDir = Files.createTempDirectory("output");
    Path sourceRoot = Files.createTempDirectory("source");
    try {
      Path javaFile = sourceRoot.resolve("Test.java");
      Files.writeString(javaFile, "public class Test {}");
      ExecutionCountStore.recordExecution("Test", 1);

      String reportPath = outputDir.resolve("report.html").toString();
      ReportGenerator.generateHtmlReport(reportPath, sourceRoot.toString(), true, true);

      assertTrue(Files.exists(outputDir.resolve("report.html")));
      assertTrue(Files.exists(outputDir.resolve("report.json")));
      assertTrue(Files.exists(outputDir.resolve("report.js")));
      assertTrue(Files.exists(outputDir.resolve("report-app.js")));

      assertHtmlContainsData(outputDir.resolve("report.html"), "Test.java");
    } finally {
      deleteRecursive(outputDir.toFile());
      deleteRecursive(sourceRoot.toFile());
    }
  }

  @Test
  void testGroupingInnerClasses() throws IOException {
    Path root = Files.createTempDirectory("inner");
    try {
      Path file = root.resolve("com/Outer.java");
      Files.createDirectories(file.getParent());
      Files.writeString(file, "class Outer { class Inner {} }");

      ExecutionCountStore.recordExecution("com.Outer", 10);
      ExecutionCountStore.recordExecution("com.Outer$Inner", 20);

      List<FileData> data = ReportGenerator.collectData(root.toString(), false);
      assertEquals(1, data.size());
      assertEquals(1L, data.get(0).getCounts().get(10));
      assertEquals(1L, data.get(0).getCounts().get(20));
    } finally {
      deleteRecursive(root.toFile());
    }
  }

  @Test
  void testCoveragePercentFromInstrumentedLines() throws IOException {
    Path root = Files.createTempDirectory("coverage");
    try {
      Path file = root.resolve("com/Outer.java");
      Files.createDirectories(file.getParent());
      Files.writeString(file, "class Outer { class Inner {} }");

      // 4 instrumentable lines across the top-level class and a nested class. The report groups
      // inner classes to the top-level source file, so they share one coverage number.
      ExecutionCountStore.recordInstrumentedLines("com.Outer", Set.of(10, 11, 12));
      ExecutionCountStore.recordInstrumentedLines("com.Outer$Inner", Set.of(20));

      // Only 2 of the 4 execute.
      ExecutionCountStore.recordExecution("com.Outer", 10);
      ExecutionCountStore.recordExecution("com.Outer$Inner", 20);

      List<FileData> data = ReportGenerator.collectData(root.toString(), false);
      assertEquals(1, data.size());

      FileData fd = data.get(0);
      assertEquals(4, fd.getInstrumentedLines().intValue());
      assertEquals(2, fd.getCoveredLines().intValue());
      assertEquals(0.5, fd.getCoveragePct().doubleValue(), 0.0001);
    } finally {
      deleteRecursive(root.toFile());
    }
  }

  @Test
  void testNeverExecutedClassReportsZeroCoverage() throws IOException {
    // The point of the library-reach report: a dependency class nothing calls must show 0%, not
    // disappear. Its lines are in the inventory (scanned from the classfile) with no executions.
    Path root = Files.createTempDirectory("coverage-unused");
    try {
      Path file = root.resolve("org/lib/Unused.java");
      Files.createDirectories(file.getParent());
      Files.writeString(file, "package org.lib; class Unused {}");

      ExecutionCountStore.recordInstrumentedLines("org.lib.Unused", Set.of(5, 6, 7));

      List<FileData> data = ReportGenerator.collectData(root.toString(), false);
      FileData fd = data.get(0);

      assertEquals(3, fd.getInstrumentedLines().intValue());
      assertEquals(0, fd.getCoveredLines().intValue());
      assertEquals(0.0, fd.getCoveragePct().doubleValue(), 0.0001);
    } finally {
      deleteRecursive(root.toFile());
    }
  }

  @Test
  void testCoverageIgnoresCountsOutsideTheInventory() throws IOException {
    /*
     * Counts rehydrated from an earlier run can name lines this run never inventoried (the source
     * shifted, or the class did not load). Those must not count as covered, or coverage exceeds
     * 100%.
     */
    Path root = Files.createTempDirectory("coverage-stale");
    try {
      Path file = root.resolve("com/Drift.java");
      Files.createDirectories(file.getParent());
      Files.writeString(file, "class Drift {}");

      ExecutionCountStore.recordInstrumentedLines("com.Drift", Set.of(1, 2));
      ExecutionCountStore.recordExecution("com.Drift", 1);
      ExecutionCountStore.recordExecution("com.Drift", 99); // outside the inventory

      List<FileData> data = ReportGenerator.collectData(root.toString(), false);
      FileData fd = data.get(0);

      assertEquals(2, fd.getInstrumentedLines().intValue());
      assertEquals(1, fd.getCoveredLines().intValue());
      assertEquals(0.5, fd.getCoveragePct().doubleValue(), 0.0001);
      assertTrue(fd.getCoveragePct() <= 1.0, "Coverage must never exceed 100%");
    } finally {
      deleteRecursive(root.toFile());
    }
  }

  @Test
  void testFileWithNoInventoryHasNoCoverage() throws IOException {
    // No classfile was scanned for this source (e.g. package-info): report no number rather than
    // a fabricated 0%.
    Path root = Files.createTempDirectory("coverage-none");
    try {
      Path file = root.resolve("com/NoClass.java");
      Files.createDirectories(file.getParent());
      Files.writeString(file, "class NoClass {}");
      ExecutionCountStore.recordInstrumentedLines("com.Other", Set.of(1));

      List<FileData> data = ReportGenerator.collectData(root.toString(), false);
      FileData fd =
          data.stream()
              .filter(f -> "com/NoClass.java".equals(f.getPath()))
              .findFirst()
              .orElseThrow();

      assertNull(fd.getCoveragePct());
      assertNull(fd.getInstrumentedLines());
    } finally {
      deleteRecursive(root.toFile());
    }
  }

  @Test
  void testExcludedPackagesTravelInTheReportPayload() throws Exception {
    Path tempDir = Files.createTempDirectory("hotpath-excludes");
    try {
      ReportGenerator.setExcludedPackages(
          Arrays.asList("org/dizitart/no2/index/fulltext/languages", " ", null));
      String output = tempDir.resolve("execution-report.html").toString();
      ReportGenerator.generateHtmlReport(output, "", false);

      String json = Files.readString(tempDir.resolve("execution-report.json"));
      assertTrue(
          json.contains("org.dizitart.no2.index.fulltext.languages"),
          "Report must advertise the build's exclusions so consumers inherit them: " + json);
    } finally {
      ReportGenerator.setExcludedPackages(List.of());
      deleteRecursive(tempDir.toFile());
    }
  }

  @Test
  void testRegenerateReportVariations() throws Exception {
    Path tempDir = Files.createTempDirectory("hotpath-regen");
    Path jsonFile = tempDir.resolve("data.json");
    Path outputFile = tempDir.resolve("report.html");

    try {
      // 1. Array-based payload (old format or shorthand)
      Files.writeString(
          jsonFile,
          "[{\"path\":\"Old.java\", \"counts\":{\"10\":5}, \"content\":\"code\", \"project\":\"p\"}]");
      ReportGenerator.regenerateReport(jsonFile.toString(), outputFile.toString());
      assertHtmlContainsData(outputFile, "Old.java");

      // 2. Object-based payload without generatedAt
      Files.writeString(
          jsonFile,
          "{\"files\":[{\"path\":\"New.java\", \"counts\":{\"5\":1}, \"content\":\"more code\", \"project\":\"p2\"}]}");
      ReportGenerator.regenerateReport(jsonFile.toString(), outputFile.toString());
      assertHtmlContainsData(outputFile, "New.java");
    } finally {
      deleteRecursive(tempDir.toFile());
    }
  }

  @Test
  void testSourceRootParsingAndProjectDerivation() throws Exception {
    Path root = Files.createTempDirectory("project-root");
    Path src = root.resolve("src");
    Files.createDirectories(src);

    try {
      List<FileData> data = ReportGenerator.collectData(src.toString(), true);
      assertNotNull(data);

      // Test empty/invalid paths
      assertTrue(ReportGenerator.collectData(null, false).isEmpty());
      assertTrue(ReportGenerator.collectData("  ", false).isEmpty());
      assertTrue(ReportGenerator.collectData("/non/existent/path/at/all", false).isEmpty());
    } finally {
      deleteRecursive(root.toFile());
    }
  }

  @Test
  void testMergingWithInnerClasses() throws Exception {
    ExecutionCountStore.reset();
    ExecutionCountStore.recordExecution("com.app.Service", 10);
    ExecutionCountStore.recordExecution("com.app.Service$Inner", 20);

    // Should merge into Service.java
    List<FileData> data = ReportGenerator.collectData("", false);
    FileData serviceFile =
        data.stream()
            .filter(f -> "com/app/Service.java".equals(f.getPath()))
            .findFirst()
            .orElseThrow();

    assertEquals(1L, serviceFile.getCounts().get(10));
    assertEquals(1L, serviceFile.getCounts().get(20));
  }

  @Test
  void testFallbackProjectDerivation() throws Exception {
    Path root = Files.createTempDirectory("my-project");
    // Create something that is NOT 'src' or 'target' to trigger fallback logic
    Path other = root.resolve("other");
    Files.createDirectories(other);
    Path java = other.resolve("App.java");
    Files.writeString(java, "public class App {}");

    List<FileData> data = ReportGenerator.collectData(other.toString(), false);
    assertFalse(data.isEmpty());
    // derivator should fall back to the last segment of the path if src/target not found
    assertEquals("other", data.get(0).getProject());

    deleteRecursive(root.toFile());
  }

  @Test
  void testCollectDataWithSourceArchive() throws Exception {
    Path tempDir = Files.createTempDirectory("archive-root");
    Path sourceArchive = tempDir.resolve("shared-library-sources.jar");
    try {
      writeSourceArchive(
          sourceArchive, "com/example/shared/SharedService.java", "class SharedService {}");

      ExecutionCountStore.recordExecution("com.example.shared.SharedService", 42);

      List<FileData> data = ReportGenerator.collectData(sourceArchive.toString(), false);

      FileData sharedFile =
          data.stream()
              .filter(f -> "com/example/shared/SharedService.java".equals(f.getPath()))
              .findFirst()
              .orElseThrow();

      assertTrue(sharedFile.getContent().contains("SharedService"));
      assertEquals(1L, sharedFile.getCounts().get(42));
      assertEquals("shared-library", sharedFile.getProject());
    } finally {
      deleteRecursive(tempDir.toFile());
    }
  }

  @Test
  void testReportLocationLogUsesFileUriAndPrintsOnce() throws IOException {
    Path outputDir = Files.createTempDirectory("report-log");
    Path sourceRoot = Files.createTempDirectory("source-root");
    Path javaFile = sourceRoot.resolve("Sample.java");
    Files.writeString(javaFile, "public class Sample {}", StandardCharsets.UTF_8);

    Logger logger = Logger.getLogger(ReportGenerator.class.getName());
    Level previousLevel = logger.getLevel();
    List<String> messages = new ArrayList<>();
    Handler handler =
        new Handler() {
          @Override
          public void publish(LogRecord record) {
            if (record != null && record.getMessage() != null) {
              messages.add(record.getMessage());
            }
          }

          @Override
          public void flush() {}

          @Override
          public void close() {}
        };

    try {
      logger.setLevel(Level.INFO);
      logger.addHandler(handler);

      String reportPath = outputDir.resolve("report.html").toString();
      ReportGenerator.generateHtmlReport(reportPath, sourceRoot.toString(), false, true);
      ReportGenerator.generateHtmlReport(reportPath, sourceRoot.toString(), false, true);

      long reportWrittenMessages =
          messages.stream().filter(m -> m.startsWith("Report written to: ")).count();
      assertEquals(1, reportWrittenMessages);

      String reportUri =
          messages.stream()
              .filter(m -> m.startsWith("Report written to: "))
              .findFirst()
              .orElseThrow()
              .substring("Report written to: ".length());

      assertTrue(reportUri.startsWith("file:///"), "Expected a file URI: " + reportUri);
      assertFalse(reportUri.startsWith("file:////"), "URI has an extra slash: " + reportUri);
    } finally {
      logger.removeHandler(handler);
      logger.setLevel(previousLevel);
      deleteRecursive(outputDir.toFile());
      deleteRecursive(sourceRoot.toFile());
    }
  }

  @Test
  void testChecksumAndRehydration() throws IOException {
    Path tempDir = Files.createTempDirectory("rehydrate-test");
    Path sourceRoot = tempDir.resolve("src");
    Files.createDirectories(sourceRoot);
    Path javaFile = sourceRoot.resolve("Service.java");
    String content = "public class Service { public void run() {} }";
    Files.writeString(javaFile, content);

    try {
      // 1. Generate a report to create valid rehydration data
      ExecutionCountStore.recordExecution("Service", 10);
      String reportPath = tempDir.resolve("report.html").toString();
      String jsonPath = tempDir.resolve("report.json").toString();
      ReportGenerator.generateHtmlReport(reportPath, sourceRoot.toString(), false, true);

      // Verify checksum was generated
      List<FileData> data = ReportGenerator.collectData(sourceRoot.toString(), false);
      String checksum = data.get(0).getChecksum();
      assertNotNull(checksum);
      assertNotEquals("0", checksum);

      /*
       * 2. A fresh append worker validates the snapshot but does not seed cumulative values into
       * its local counters. Its replaceable sidecar contribution is folded with earlier workers
       * under the report lock, which avoids counting the old cumulative snapshot again.
       */
      ExecutionCountStore.reset();
      ReportGenerator.rehydrate(jsonPath, sourceRoot.toString());
      assertEquals(0L, ExecutionCountStore.getCount("Service", 10));

      // 3. Drift is rejected when append aggregation joins the old and new checksums.
      Files.writeString(javaFile, content + "// drift!");
      ExecutionCountStore.reset();
      ReportGenerator.rehydrate(jsonPath, sourceRoot.toString());
      ReportGenerator.setMeasurementSettings(true, List.of(), List.of(), "");
      assertThrows(
          IOException.class,
          () -> ReportGenerator.generateHtmlReport(reportPath, sourceRoot.toString(), false, true));

    } finally {
      deleteRecursive(tempDir.toFile());
    }
  }

  @Test
  void appendContributionCarriesTheInstrumentedLineInventoryForward() throws IOException {
    // Each worker carries its own denominator in a sidecar. The cumulative fold retains a prior
    // worker's inventory without injecting it into the new worker's local counters.
    Path tempDir = Files.createTempDirectory("rehydrate-inventory");
    Path sourceRoot = tempDir.resolve("src");
    Files.createDirectories(sourceRoot);
    Files.writeString(
        sourceRoot.resolve("Service.java"), "public class Service { public void run() {} }");

    try {
      ExecutionCountStore.recordInstrumentedLines("Service", Set.of(10, 11, 12, 13));
      ExecutionCountStore.recordExecution("Service", 10);
      ReportGenerator.setMeasurementSettings(true, List.of(), List.of(), "");
      String jsonPath = tempDir.resolve("report.json").toString();
      ReportGenerator.generateHtmlReport(
          tempDir.resolve("report.html").toString(), sourceRoot.toString(), false, true);

      // A second JVM: counts and inventory both start empty, exactly as a fresh worker would.
      ExecutionCountStore.reset();
      ReportGenerator.rehydrate(jsonPath, sourceRoot.toString());

      assertNull(ExecutionCountStore.getInstrumentedLinesSnapshot().get("Service"));
      JsonNode file =
          new ObjectMapper().readTree(Files.readString(Path.of(jsonPath))).path("files").get(0);
      assertEquals(4, file.path("instrumentedLines").asInt());
      assertEquals(1, file.path("coveredLines").asInt());
    } finally {
      deleteRecursive(tempDir.toFile());
    }
  }

  @Test
  void testRehydrateAcceptsLegacyPayloadForAppendValidation() throws IOException {
    Path tempDir = Files.createTempDirectory("rehydrate-log-test");
    Path sourceRoot = tempDir.resolve("src");
    Files.createDirectories(sourceRoot);
    // Write a source file whose checksum will differ from the one saved in the report
    Files.writeString(sourceRoot.resolve("Drifted.java"), "public class Drifted { }");
    Path jsonFile = tempDir.resolve("report.json");
    Files.writeString(
        jsonFile,
        "{\"files\":[{\"path\":\"Drifted.java\", \"counts\":{\"1\":10}, \"checksum\":\"OLD\"}]}");

    try {
      ExecutionCountStore.reset();

      ReportGenerator.rehydrate(jsonFile.toString(), sourceRoot.toString());
      assertEquals(0L, ExecutionCountStore.getCount("Drifted", 1));
    } finally {
      deleteRecursive(tempDir.toFile());
    }
  }

  @Test
  void testRehydrateFromNonExistentFile() {
    // Should just return silently
    ReportGenerator.rehydrate("non-existent.json", "");
  }

  /**
   * Regression test: two source roots each contain a file named SpatialIndex.java but under
   * different packages. Execution counts for org.dizitart.no2.index.SpatialIndex must be matched to
   * the nitrite source file, not to the micronaut annotation that shares the same simple filename.
   */
  @Test
  void testSameFilenameInDifferentPackagesIsNotConfused() throws IOException {
    Path micronautRoot = Files.createTempDirectory("micronaut-src");
    Path nitriteRoot = Files.createTempDirectory("nitrite-src");

    try {
      // Micronaut: io/micronaut/data/annotation/SpatialIndex.java
      Path micronautFile = micronautRoot.resolve("io/micronaut/data/annotation/SpatialIndex.java");
      Files.createDirectories(micronautFile.getParent());
      Files.writeString(
          micronautFile, "package io.micronaut.data.annotation; @interface SpatialIndex {}");

      // Nitrite: org/dizitart/no2/index/SpatialIndex.java
      Path nitriteFile = nitriteRoot.resolve("org/dizitart/no2/index/SpatialIndex.java");
      Files.createDirectories(nitriteFile.getParent());
      Files.writeString(nitriteFile, "package org.dizitart.no2.index; class SpatialIndex {}");

      ExecutionCountStore.recordExecution("org.dizitart.no2.index.SpatialIndex", 42);

      // Micronaut source is listed first — the old filename-only fallback would return it wrongly
      String sourcePath =
          micronautRoot.toAbsolutePath() + File.pathSeparator + nitriteRoot.toAbsolutePath();
      List<FileData> data = ReportGenerator.collectData(sourcePath, false);

      FileData nitriteData =
          data.stream()
              .filter(f -> "org/dizitart/no2/index/SpatialIndex.java".equals(f.getPath()))
              .findFirst()
              .orElseThrow(
                  () -> new AssertionError("Nitrite SpatialIndex.java not found in report"));

      assertEquals(
          1L, nitriteData.getCounts().get(42), "Counts must be on the nitrite SpatialIndex");
      assertTrue(
          nitriteData.getContent().contains("org.dizitart.no2.index"),
          "Content should be from nitrite, not micronaut, but was: " + nitriteData.getContent());
    } finally {
      deleteRecursive(micronautRoot.toFile());
      deleteRecursive(nitriteRoot.toFile());
    }
  }

  private void deleteRecursive(File file) {
    File[] children = file.listFiles();
    if (children != null) {
      for (File child : children) {
        deleteRecursive(child);
      }
    }
    file.delete();
  }

  private void writeSourceArchive(Path archive, String entryPath, String content)
      throws IOException {
    ArchiveFixture.write(archive, Map.of(entryPath, content.getBytes(StandardCharsets.UTF_8)));
  }

  @Test
  void appendDeltasAreCountsOnlyAndSequenced() throws IOException {
    Path tempDir = Files.createTempDirectory("append-delta");
    Path sourceRoot = Files.createTempDirectory("append-source");
    try {
      Path javaFile = sourceRoot.resolve("Test.java");
      Files.writeString(javaFile, "public class Test {}");

      String reportPath = tempDir.resolve("report.html").toString();
      Path jsonlPath = tempDir.resolve("report-deltas.jsonl");

      // First run (firstInJvm = true)
      ExecutionCountStore.recordInstrumentedLines("Test", Set.of(1, 2, 3));
      ExecutionCountStore.recordExecution("Test", 1);
      ReportGenerator.generateHtmlReport(reportPath, sourceRoot.toString(), true, true);
      assertTrue(Files.exists(jsonlPath), "JSONL should exist after first run");

      // Second run (firstInJvm = false) -> should create delta
      ExecutionCountStore.recordExecution("Test", 2);
      ReportGenerator.generateHtmlReport(reportPath, sourceRoot.toString(), false, false);

      String content = Files.readString(jsonlPath);
      assertTrue(content.contains("\"Test.java\""));
      assertTrue(content.contains("\"1\":1"));
      assertTrue(content.contains("\"2\":1"));

      String[] records = content.strip().split("\\R", 0);
      JsonNode latest = new ObjectMapper().readTree(records[records.length - 1]);
      JsonNode file =
          latest.path("files").findParents("path").stream()
              .filter(parent -> "Test.java".equals(parent.path("path").asText()))
              .findFirst()
              .orElseThrow();
      assertTrue(file.path("content").isMissingNode() || file.path("content").isNull());
      assertTrue(latest.path("generatedAt").asLong() > 0);
      assertEquals(2, latest.path("sequence").asLong());
      assertEquals(3, file.path("instrumentedLineNumbers").size());
      assertTrue(file.path("instrumentedLineNumbers").toString().contains("1"));
      assertTrue(file.path("instrumentedLineNumbers").toString().contains("2"));
      assertTrue(file.path("instrumentedLineNumbers").toString().contains("3"));
      assertEquals(3, file.path("instrumentedLines").asInt());
      assertEquals(2, file.path("coveredLines").asInt());
      assertEquals(2.0 / 3.0, file.path("coveragePct").asDouble());
      assertEquals(1, file.path("counts").path("2").asInt());
      assertFalse(file.path("counts").has("1"), "Earlier flush hits must remain deltas");
    } finally {
      deleteRecursive(tempDir.toFile());
      deleteRecursive(sourceRoot.toFile());
    }
  }

  @Test
  void disabledHtmlStillWritesTheDataFiles() throws IOException {
    Path tempDir = Files.createTempDirectory("html-off");
    Path sourceRoot = Files.createTempDirectory("html-off-src");
    try {
      Files.writeString(sourceRoot.resolve("Test.java"), "public class Test {}");
      Path report = tempDir.resolve("report.html");

      ReportGenerator.setHtmlReport(false);
      ReportGenerator.generateHtmlReport(
          report.toString(), sourceRoot.toString(), false, true, true);

      assertFalse(Files.exists(report), "html=false must not write the page");
      assertTrue(Files.exists(tempDir.resolve("report.json")));
      assertTrue(Files.exists(tempDir.resolve("report.js")));
      assertTrue(Files.exists(tempDir.resolve("report-deltas.jsonl")));
    } finally {
      deleteRecursive(tempDir.toFile());
      deleteRecursive(sourceRoot.toFile());
    }
  }

  @Test
  void pageIsRenderedAfterTheRunFromItsSavedContributions() throws IOException {
    Path tempDir = Files.createTempDirectory("html-after");
    Path sourceRoot = Files.createTempDirectory("html-after-src");
    try {
      Files.writeString(sourceRoot.resolve("Test.java"), "public class Test {}");
      Path report = tempDir.resolve("report.html");

      ReportGenerator.setMeasurementSettings(true, List.of(), List.of(), "");
      ReportGenerator.setHtmlReport(false);
      ReportGenerator.generateHtmlReport(
          report.toString(), sourceRoot.toString(), false, true, true);
      assertFalse(Files.exists(report));

      ReportPayload merged = ReportAppendStore.mergeSavedRuns(new ReportPaths(report));
      assertTrue(merged.files.get(0).getContent().contains("public class Test"));

      ReportGenerator.renderFromRuns(report.toString());
      assertTrue(Files.exists(report), "the page must be rendered after the run");
    } finally {
      deleteRecursive(tempDir.toFile());
      deleteRecursive(sourceRoot.toFile());
    }
  }

  /** File names are random run ids, so their order says nothing about which run came last. */
  @Test
  void savedRunsAreRenderedWithTheLatestRunsProjectGraph() throws IOException {
    Path tempDir = Files.createTempDirectory("latest-run");
    try {
      Path report = tempDir.resolve("report.html");
      ReportPaths paths = new ReportPaths(report);
      Files.createDirectories(paths.runDirectory);
      saveRun(paths, "b-latest", 2_000L);
      saveRun(paths, "a-earlier", 1_000L);

      ReportGenerator.renderFromRuns(report.toString());

      JsonNode rendered = new ObjectMapper().readTree(embeddedPayload(report));
      assertEquals("b-latest", rendered.path("projectGraph").path("root").asText());
      assertEquals("b-latest", rendered.path("measurements").path("runId").asText());
    } finally {
      deleteRecursive(tempDir.toFile());
    }
  }

  private static void saveRun(ReportPaths paths, String runId, long generatedAt)
      throws IOException {
    MeasurementData measurements = new MeasurementData(2, runId, List.of(), List.of(), "inventory");
    ReportPayload run =
        new ReportPayload(
            generatedAt,
            List.of(),
            List.of(),
            measurements,
            "FINAL",
            null,
            null,
            new ProjectGraph(runId, List.of(), List.of()));
    Files.writeString(
        ReportAppendStore.contributionPath(paths, runId), ReportJson.encodeSnapshot(run));
  }

  @Test
  void reportSidecarsUseTheConfiguredStemWithoutAnHtmlExtension() {
    Path output = Path.of("reports", "daily");
    ReportPaths paths = new ReportPaths(output);
    assertEquals(output, paths.htmlPath);
    assertEquals(output.resolveSibling("daily.json"), paths.jsonPath);
    assertEquals(output.resolveSibling("daily.js"), paths.jsonpPath);
    assertEquals(output.resolveSibling("daily-deltas.jsonl"), paths.jsonlPath);
    assertEquals(output.resolveSibling("daily-runs"), paths.runDirectory);
    assertEquals(output.resolveSibling("daily.lock"), paths.lockPath);
  }

  @Test
  void renderingFromRunsFailsWhenNothingWasSaved() throws IOException {
    Path tempDir = Files.createTempDirectory("html-none");
    try {
      String report = tempDir.resolve("report.html").toString();
      assertThrows(IOException.class, () -> ReportGenerator.renderFromRuns(report));
    } finally {
      deleteRecursive(tempDir.toFile());
    }
  }

  @Test
  void newlyDiscoveredSourceRendersIntoLiveHtml() throws IOException {
    Path tempDir = Files.createTempDirectory("new-live-source");
    Path sourceRoot = Files.createTempDirectory("new-live-source-src");
    try {
      Path report = tempDir.resolve("report.html");
      Files.writeString(sourceRoot.resolve("Early.java"), "public class Early {}");
      ReportGenerator.generateHtmlReport(report.toString(), sourceRoot.toString(), false, true);

      Files.writeString(
          sourceRoot.resolve("Late.java"), "public class Late { public void discovered() {} }");
      ExecutionCountStore.recordExecution("Late", 1);
      ReportGenerator.generateHtmlReport(report.toString(), sourceRoot.toString(), false, false);

      assertHtmlContainsData(report, "Late.java");
    } finally {
      deleteRecursive(tempDir.toFile());
      deleteRecursive(sourceRoot.toFile());
    }
  }

  @Test
  void failedDeltaPublishRetriesWithoutAdvancingItsSequence() throws IOException {
    Path tempDir = Files.createTempDirectory("failed-delta-publish");
    Path sourceRoot = Files.createTempDirectory("failed-delta-source");
    try {
      Files.writeString(sourceRoot.resolve("Test.java"), "public class Test {}");
      Path report = tempDir.resolve("report.html");
      Path deltaPath = tempDir.resolve("report-deltas.jsonl");
      Files.createDirectory(deltaPath);
      ExecutionCountStore.recordExecution("Test", 1);

      assertThrows(
          IOException.class,
          () ->
              ReportGenerator.generateHtmlReport(report.toString(), sourceRoot.toString(), false));

      Files.delete(deltaPath);
      ReportGenerator.generateHtmlReport(report.toString(), sourceRoot.toString(), false);

      String[] records = Files.readString(deltaPath).strip().split("\\R", 0);
      assertEquals(1, records.length);
      JsonNode delta = new ObjectMapper().readTree(records[0]);
      assertEquals(1, delta.path("sequence").asLong());
      JsonNode file = delta.path("files").get(0);
      assertEquals(1, file.path("counts").path("1").asInt());
    } finally {
      deleteRecursive(tempDir.toFile());
      deleteRecursive(sourceRoot.toFile());
    }
  }

  @Test
  void failedJournalAppendNeverAdvertisesItsSequence() throws IOException {
    Path tempDir = Files.createTempDirectory("journal-failure");
    Path sourceRoot = Files.createTempDirectory("journal-failure-src");
    try {
      Files.writeString(sourceRoot.resolve("Test.java"), "public class Test {}");
      String report = tempDir.resolve("report.html").toString();
      Path journal = tempDir.resolve("report-deltas.jsonl");
      Path saved = tempDir.resolve("saved.jsonl");
      ExecutionCountStore.recordExecution("Test", 1);
      ReportGenerator.generateHtmlReport(report, sourceRoot.toString(), false);

      Files.move(journal, saved);
      Files.createDirectory(journal);
      ExecutionCountStore.recordExecution("Test", 1);
      assertThrows(
          IOException.class,
          () -> ReportGenerator.generateHtmlReport(report, sourceRoot.toString(), false));
      assertEquals(1, watermark(tempDir.resolve("report.json")));

      Files.delete(journal);
      Files.move(saved, journal);
      ExecutionCountStore.recordExecution("Test", 1);
      ReportGenerator.generateHtmlReport(report, sourceRoot.toString(), false);

      List<JsonNode> deltas = journalRecords(journal);
      assertEquals(2, deltas.size());
      assertEquals(2, deltas.get(1).path("sequence").asLong());
      assertEquals(2, hits(deltas.get(1)), "The retry carries everything since sequence 1");
      assertEquals(2, watermark(tempDir.resolve("report.json")));
    } finally {
      deleteRecursive(tempDir.toFile());
      deleteRecursive(sourceRoot.toFile());
    }
  }

  @Test
  void failedSnapshotLeavesTheJournalledSequencePublished() throws IOException {
    Path tempDir = Files.createTempDirectory("snapshot-failure");
    Path sourceRoot = Files.createTempDirectory("snapshot-failure-src");
    try {
      Files.writeString(sourceRoot.resolve("Test.java"), "public class Test {}");
      String report = tempDir.resolve("report.html").toString();
      Path json = tempDir.resolve("report.json");
      ExecutionCountStore.recordExecution("Test", 1);
      ReportGenerator.generateHtmlReport(report, sourceRoot.toString(), false);

      // A non-empty directory cannot be replaced by the snapshot's atomic move.
      Files.delete(json);
      Files.createDirectory(json);
      Path blocker = Files.writeString(json.resolve("blocker"), "");
      ExecutionCountStore.recordExecution("Test", 1);
      assertThrows(
          IOException.class,
          () -> ReportGenerator.generateHtmlReport(report, sourceRoot.toString(), false));

      Files.delete(blocker);
      Files.delete(json);
      ExecutionCountStore.recordExecution("Test", 1);
      ReportGenerator.generateHtmlReport(report, sourceRoot.toString(), false);

      List<JsonNode> deltas = journalRecords(tempDir.resolve("report-deltas.jsonl"));
      assertEquals(3, deltas.size());
      for (int i = 0; i < deltas.size(); i++) {
        assertEquals(i + 1, deltas.get(i).path("sequence").asLong());
        assertEquals(1, hits(deltas.get(i)), "A published sequence is never re-sent");
      }
      assertEquals(3, watermark(json));
    } finally {
      deleteRecursive(tempDir.toFile());
      deleteRecursive(sourceRoot.toFile());
    }
  }

  @Test
  void partialJournalRecordIsCutBeforeTheNextAppend() throws IOException {
    Path tempDir = Files.createTempDirectory("torn-journal");
    Path sourceRoot = Files.createTempDirectory("torn-journal-src");
    try {
      Files.writeString(sourceRoot.resolve("Test.java"), "public class Test {}");
      String report = tempDir.resolve("report.html").toString();
      Path journal = tempDir.resolve("report-deltas.jsonl");
      ExecutionCountStore.recordExecution("Test", 1);
      ReportGenerator.generateHtmlReport(report, sourceRoot.toString(), false);

      Files.writeString(journal, "{\"kind\":\"del" + "x".repeat(20_000), StandardOpenOption.APPEND);
      ExecutionCountStore.recordExecution("Test", 1);
      ReportGenerator.generateHtmlReport(report, sourceRoot.toString(), false);

      List<JsonNode> deltas = journalRecords(journal);
      assertEquals(2, deltas.size());
      assertEquals(2, deltas.get(1).path("sequence").asLong());
    } finally {
      deleteRecursive(tempDir.toFile());
      deleteRecursive(sourceRoot.toFile());
    }
  }

  @Test
  void anotherRunRecoversAContributionThatWasJournalledButNotCommitted() throws IOException {
    Path tempDir = Files.createTempDirectory("uncommitted-contribution");
    Path sourceRoot = Files.createTempDirectory("uncommitted-contribution-src");
    try {
      Files.writeString(sourceRoot.resolve("Test.java"), "public class Test {}");
      ReportGenerator.setMeasurementSettings(true, List.of(), List.of(), "");
      String report = tempDir.resolve("report.html").toString();
      ExecutionCountStore.recordExecution("Test", 1);
      ReportGenerator.generateHtmlReport(report, sourceRoot.toString(), false);
      Path contribution = onlyContribution(tempDir);
      byte[] firstContribution = Files.readAllBytes(contribution);
      ExecutionCountStore.recordExecution("Test", 1);
      ReportGenerator.generateHtmlReport(report, sourceRoot.toString(), false);

      // The disk as left by a writer that died between journalling sequence 2 and committing it.
      String name = contribution.getFileName().toString();
      Files.move(contribution, contribution.resolveSibling(name.replace(".json", ".pending")));
      Files.write(contribution, firstContribution);

      ReportPayload merged = publishAsAnotherRun(report, contribution);

      assertEquals(2L, merged.files.get(0).getCounts().get(1));
      assertEquals(2L, merged.deltaWatermarks.get(name.replace(".json", "")));
    } finally {
      deleteRecursive(tempDir.toFile());
      deleteRecursive(sourceRoot.toFile());
    }
  }

  @Test
  void anotherRunDiscardsAStagedContributionWhoseDeltaWasNeverJournalled() throws IOException {
    Path tempDir = Files.createTempDirectory("unjournalled-contribution");
    Path sourceRoot = Files.createTempDirectory("unjournalled-contribution-src");
    try {
      Files.writeString(sourceRoot.resolve("Test.java"), "public class Test {}");
      ReportGenerator.setMeasurementSettings(true, List.of(), List.of(), "");
      String report = tempDir.resolve("report.html").toString();
      Path journal = tempDir.resolve("report-deltas.jsonl");
      Path saved = tempDir.resolve("saved.jsonl");
      ExecutionCountStore.recordExecution("Test", 1);
      ReportGenerator.generateHtmlReport(report, sourceRoot.toString(), false);
      Path contribution = onlyContribution(tempDir);

      Files.move(journal, saved);
      Files.createDirectory(journal);
      ExecutionCountStore.recordExecution("Test", 1);
      assertThrows(
          IOException.class,
          () -> ReportGenerator.generateHtmlReport(report, sourceRoot.toString(), false));
      Files.delete(journal);
      Files.move(saved, journal);

      ReportPayload merged = publishAsAnotherRun(report, contribution);

      assertEquals(1L, merged.files.get(0).getCounts().get(1));
    } finally {
      deleteRecursive(tempDir.toFile());
      deleteRecursive(sourceRoot.toFile());
    }
  }

  @Test
  @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  void failedDeferredWriteKeepsTheStagedContributionRecoverable() throws Exception {
    Path tempDir = Files.createTempDirectory("deferred-failure");
    Path sourceRoot = Files.createTempDirectory("deferred-failure-src");
    try {
      Path contribution = leaveSecondSequenceUncommitted(tempDir, sourceRoot);
      String report = tempDir.resolve("report.html").toString();
      Path deferred = sibling(contribution, ".deferred");
      Files.createDirectory(deferred);
      Path blocker = Files.writeString(deferred.resolve("blocker"), "");

      ExecutionCountStore.recordExecution("Test", 1);
      whileAnotherProcessHoldsTheLock(
          tempDir,
          () ->
              assertThrows(
                  IOException.class,
                  () -> ReportGenerator.generateHtmlReport(report, sourceRoot.toString(), false)));
      Files.delete(blocker);
      Files.delete(deferred);

      ReportPayload merged = publishAsAnotherRun(report, contribution);

      assertEquals(2L, merged.files.get(0).getCounts().get(1));
    } finally {
      deleteRecursive(tempDir.toFile());
      deleteRecursive(sourceRoot.toFile());
    }
  }

  @Test
  @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  void anotherRunJournalsADeferredContributionBeforeShowingIt() throws Exception {
    Path tempDir = Files.createTempDirectory("deferred-other");
    Path sourceRoot = Files.createTempDirectory("deferred-other-src");
    try {
      Path contribution = leaveSecondSequenceUncommitted(tempDir, sourceRoot);
      String report = tempDir.resolve("report.html").toString();
      Path journal = tempDir.resolve("report-deltas.jsonl");
      deferOneMoreHit(tempDir, sourceRoot);

      ReportPayload merged = publishAsAnotherRun(report, contribution);

      assertEquals(3L, merged.files.get(0).getCounts().get(1));
      assertEquals(3L, merged.deltaWatermarks.values().iterator().next());
      assertEquals(3L, replayedHits(journal, 0));
      assertFalse(Files.exists(sibling(contribution, ".pending")));
      assertFalse(Files.exists(sibling(contribution, ".deferred")));
      assertFalse(Files.exists(sibling(contribution, ".claimed")));

      // The originating run resumes: it must carry on after the sequence published for it.
      ExecutionCountStore.recordExecution("Test", 1);
      ReportGenerator.generateHtmlReport(report, sourceRoot.toString(), false);

      assertEquals(4L, replayedHits(journal, 0));
      Path snapshot = tempDir.resolve("report.json");
      assertEquals(4L, snapshotHits(snapshot));
      assertEquals(4L, watermark(snapshot));
      // A viewer holding the other run's snapshot applies only what follows its watermark.
      assertEquals(4L, merged.files.get(0).getCounts().get(1) + replayedHits(journal, 3));
    } finally {
      deleteRecursive(tempDir.toFile());
      deleteRecursive(sourceRoot.toFile());
    }
  }

  @Test
  @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  void originatingRunPublishesItsOwnDeferredHitsOnce() throws Exception {
    Path tempDir = Files.createTempDirectory("deferred-self");
    Path sourceRoot = Files.createTempDirectory("deferred-self-src");
    try {
      leaveSecondSequenceUncommitted(tempDir, sourceRoot);
      String report = tempDir.resolve("report.html").toString();
      deferOneMoreHit(tempDir, sourceRoot);

      ExecutionCountStore.recordExecution("Test", 1);
      ReportGenerator.generateHtmlReport(report, sourceRoot.toString(), false);

      Path journal = tempDir.resolve("report-deltas.jsonl");
      List<JsonNode> deltas = journalRecords(journal);
      assertEquals(4, deltas.size());
      for (int i = 0; i < deltas.size(); i++) {
        assertEquals(i + 1, deltas.get(i).path("sequence").asLong());
      }
      assertEquals(4L, replayedHits(journal, 0));
      assertEquals(4L, snapshotHits(tempDir.resolve("report.json")));
      assertEquals(4L, watermark(tempDir.resolve("report.json")));
    } finally {
      deleteRecursive(tempDir.toFile());
      deleteRecursive(sourceRoot.toFile());
    }
  }

  /** Records a hit and flushes while the lock is unavailable, so the flush is deferred. */
  private static void deferOneMoreHit(Path reportDir, Path sourceRoot) throws Exception {
    String report = reportDir.resolve("report.html").toString();
    ExecutionCountStore.recordExecution("Test", 1);
    whileAnotherProcessHoldsTheLock(
        reportDir,
        () ->
            assertDoesNotThrow(
                () -> ReportGenerator.generateHtmlReport(report, sourceRoot.toString(), false)));
  }

  /** Hits on line 1 summed over the journal records after {@code sequence}. */
  private static long replayedHits(Path journal, long sequence) throws IOException {
    return journalRecords(journal).stream()
        .filter(delta -> delta.path("sequence").asLong() > sequence)
        .mapToLong(ReportGeneratorTest::hits)
        .sum();
  }

  private static long snapshotHits(Path snapshot) throws IOException {
    return hits(new ObjectMapper().readTree(snapshot.toFile()));
  }

  /**
   * Publishes two sequences in append mode, then arranges the disk as left when the second one's
   * commit failed: the first contribution current, the second still staged.
   *
   * @return this run's contribution file
   */
  private static Path leaveSecondSequenceUncommitted(Path reportDir, Path sourceRoot)
      throws IOException {
    Files.writeString(sourceRoot.resolve("Test.java"), "public class Test {}");
    ReportGenerator.setMeasurementSettings(true, List.of(), List.of(), "");
    String report = reportDir.resolve("report.html").toString();
    ExecutionCountStore.recordExecution("Test", 1);
    ReportGenerator.generateHtmlReport(report, sourceRoot.toString(), false);
    Path contribution = onlyContribution(reportDir);
    byte[] first = Files.readAllBytes(contribution);
    ExecutionCountStore.recordExecution("Test", 1);
    ReportGenerator.generateHtmlReport(report, sourceRoot.toString(), false);

    Files.move(contribution, sibling(contribution, ".pending"));
    Files.write(contribution, first);
    return contribution;
  }

  private static Path sibling(Path contribution, String suffix) {
    String name = String.valueOf(contribution.getFileName());
    return contribution.resolveSibling(name.replace(".json", suffix));
  }

  private static void whileAnotherProcessHoldsTheLock(Path reportDir, Runnable action)
      throws Exception {
    Process holder =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp",
                ClassPathEntries.location(LockHolder.class).toString(),
                LockHolder.class.getName(),
                reportDir.resolve("report.lock").toString())
            .redirectError(ProcessBuilder.Redirect.INHERIT)
            .start();
    System.setProperty("jvmhotpath.appendLockTimeoutMillis", "100");
    try (BufferedReader output =
        new BufferedReader(
            new InputStreamReader(holder.getInputStream(), StandardCharsets.UTF_8))) {
      assertEquals(LockHolder.LOCKED, output.readLine());
      action.run();
    } finally {
      System.clearProperty("jvmhotpath.appendLockTimeoutMillis");
      holder.getOutputStream().close();
      if (!holder.waitFor(10, TimeUnit.SECONDS)) {
        holder.destroyForcibly();
      }
    }
  }

  @Test
  @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  void connectedViewerReceivesADeltaWhoseSnapshotFailed() throws Exception {
    Path tempDir = Files.createTempDirectory("viewer-catch-up");
    Path sourceRoot = Files.createTempDirectory("viewer-catch-up-src");
    HotpathServer.start(0);
    try (Socket viewer = new Socket(InetAddress.getLoopbackAddress(), HotpathServer.getPort())) {
      Files.writeString(sourceRoot.resolve("Test.java"), "public class Test {}");
      String report = tempDir.resolve("report.html").toString();
      Path json = tempDir.resolve("report.json");
      ExecutionCountStore.recordExecution("Test", 1);
      ReportGenerator.generateHtmlReport(report, sourceRoot.toString(), false);
      BufferedReader events = subscribe(viewer);

      Files.delete(json);
      Files.createDirectory(json);
      Path blocker = Files.writeString(json.resolve("blocker"), "");
      ExecutionCountStore.recordExecution("Test", 1);
      assertThrows(
          IOException.class,
          () -> ReportGenerator.generateHtmlReport(report, sourceRoot.toString(), false));
      Files.delete(blocker);
      Files.delete(json);
      ReportGenerator.generateHtmlReport(report, sourceRoot.toString(), false);

      awaitLine(events, "\"sequence\":2");
    } finally {
      HotpathServer.stop();
      deleteRecursive(tempDir.toFile());
      deleteRecursive(sourceRoot.toFile());
    }
  }

  /** Opens the event stream and returns once the server has acknowledged the subscription. */
  private static BufferedReader subscribe(Socket viewer) throws IOException {
    viewer.setSoTimeout(5_000);
    viewer
        .getOutputStream()
        .write("GET /stream HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n".getBytes(StandardCharsets.UTF_8));
    BufferedReader events =
        new BufferedReader(new InputStreamReader(viewer.getInputStream(), StandardCharsets.UTF_8));
    awaitLine(events, ": subscribed");
    return events;
  }

  private static void awaitLine(BufferedReader events, String expected) throws IOException {
    String line;
    do {
      line = events.readLine();
      assertNotNull(line, "Stream closed before: " + expected);
    } while (!line.contains(expected));
  }

  private static Path onlyContribution(Path reportDir) throws IOException {
    try (Stream<Path> files = Files.list(reportDir.resolve("report-runs"))) {
      return files.filter(file -> file.toString().endsWith(".json")).findFirst().orElseThrow();
    }
  }

  /** Merges as a second JVM would: same measurement settings, its own run id, no hits. */
  private static ReportPayload publishAsAnotherRun(String report, Path contribution)
      throws IOException {
    MeasurementData first = ReportJson.readSnapshot(contribution).measurements;
    MeasurementData second =
        new MeasurementData(
            first.schemaVersion,
            "another-run",
            first.includePackages,
            first.excludePackages,
            first.inventoryFingerprint);
    ReportPayload local =
        new ReportPayload(
            System.currentTimeMillis(), List.of(), List.of(), second, "LIVE", null, null, null);
    ReportAppendStore store = new ReportAppendStore(second, null);
    ReportPaths paths = ReportPaths.resolve(report);
    store.recover(paths);
    return store.mergeWithOtherRuns(paths, local);
  }

  private static List<JsonNode> journalRecords(Path journal) throws IOException {
    List<JsonNode> records = new ArrayList<>();
    for (String line : Files.readAllLines(journal)) {
      records.add(new ObjectMapper().readTree(line));
    }
    return records;
  }

  private static long watermark(Path snapshot) throws IOException {
    return new ObjectMapper()
        .readTree(snapshot.toFile())
        .path("deltaWatermarks")
        .elements()
        .next()
        .asLong();
  }

  private static long hits(JsonNode delta) {
    return delta.path("files").get(0).path("counts").path("1").asLong();
  }

  @Test
  void nonAppendRunStartsAFreshDeltaStream() throws IOException {
    Path tempDir = Files.createTempDirectory("fresh-deltas");
    Path sourceRoot = Files.createTempDirectory("fresh-deltas-src");
    try {
      Files.writeString(sourceRoot.resolve("Test.java"), "public class Test {}");
      Path jsonlPath = tempDir.resolve("report-deltas.jsonl");
      Files.writeString(jsonlPath, "{\"earlierJvm\":true}\n");

      ExecutionCountStore.recordExecution("Test", 1);
      ReportGenerator.generateHtmlReport(
          tempDir.resolve("report.html").toString(), sourceRoot.toString(), false, true);

      String content = Files.readString(jsonlPath);
      assertFalse(content.contains("earlierJvm"), "An earlier JVM's deltas must not survive");
      assertTrue(content.contains("\"Test.java\""));
    } finally {
      deleteRecursive(tempDir.toFile());
      deleteRecursive(sourceRoot.toFile());
    }
  }

  @Test
  void appendRunKeepsEarlierDeltas() throws IOException {
    Path tempDir = Files.createTempDirectory("append-deltas");
    Path sourceRoot = Files.createTempDirectory("append-deltas-src");
    try {
      Files.writeString(sourceRoot.resolve("Test.java"), "public class Test {}");
      Path jsonlPath = tempDir.resolve("report-deltas.jsonl");
      Files.writeString(jsonlPath, "{\"earlierJvm\":true}\n");

      ReportGenerator.setMeasurementSettings(true, List.of(), List.of(), "");
      ExecutionCountStore.recordExecution("Test", 1);
      ReportGenerator.generateHtmlReport(
          tempDir.resolve("report.html").toString(), sourceRoot.toString(), false, true);

      assertTrue(Files.readString(jsonlPath).contains("earlierJvm"));
    } finally {
      deleteRecursive(tempDir.toFile());
      deleteRecursive(sourceRoot.toFile());
    }
  }

  @Test
  void deltaSnapshotsKeepSamePathFilesSeparateAcrossProjects() throws IOException {
    Path tempDir = Files.createTempDirectory("project-deltas");
    Path firstRoot = Files.createTempDirectory("project-one");
    Path secondRoot = Files.createTempDirectory("project-two");
    try {
      Files.writeString(firstRoot.resolve("Test.java"), "public class Test {}");
      Files.writeString(secondRoot.resolve("Test.java"), "public class OtherTest {}");
      ExecutionCountStore.recordExecution("Test", 1);

      String sourcePath = firstRoot + File.pathSeparator + secondRoot;
      String reportPath = tempDir.resolve("report.html").toString();
      Path jsonlPath = tempDir.resolve("report-deltas.jsonl");
      ReportGenerator.generateHtmlReport(reportPath, sourcePath, false, true);
      String firstFlush = Files.readString(jsonlPath);

      ReportGenerator.generateHtmlReport(reportPath, sourcePath, false, false);

      assertEquals(
          firstFlush,
          Files.readString(jsonlPath),
          "An unchanged file must not look new because another project uses the same path");
    } finally {
      deleteRecursive(tempDir.toFile());
      deleteRecursive(firstRoot.toFile());
      deleteRecursive(secondRoot.toFile());
    }
  }

  /**
   * The HTML embed is what a reader sees before any polling happens, so it has to describe the run
   * that finished - not the first flush of it. The page is rendered once per JVM, so every count
   * recorded afterwards (a thread pool draining during shutdown, say) reaches the sibling JSON and
   * not the page: the reader opens a stale report that corrects itself a poll later, every refresh.
   * Forcing the render is what the shutdown hook does about it, so both halves are pinned here -
   * that an unforced re-flush really does leave the embed behind, and that a forced one repairs it.
   */
  @Test
  void testForcedRenderRefreshesTheEmbeddedPayload() throws Exception {
    Path outputDir = Files.createTempDirectory("final-embed");
    Path sourceRoot = Files.createTempDirectory("final-embed-src");
    try {
      Files.writeString(sourceRoot.resolve("Early.java"), "public class Early {}");
      Files.writeString(sourceRoot.resolve("Late.java"), "public class Late {}");
      ExecutionCountStore.recordExecution("Early", 1);

      Path html = outputDir.resolve("report.html");
      String reportPath = html.toString();
      ReportGenerator.generateHtmlReport(reportPath, sourceRoot.toString(), false);
      String initialHtml = Files.readString(html);
      JsonNode initialPayload = new ObjectMapper().readTree(embeddedPayload(html));
      long initialGeneratedAt = initialPayload.path("generatedAt").asLong();
      // Every source file is inventoried from the first flush; it is the COUNTS that arrive late,
      // which is why a stale embed shows the file at zero and the tree hides it.
      assertEquals(
          0, embeddedCount(html, "Late.java"), "the first flush cannot know about later work");

      // Work recorded after that flush, the way a pool draining at shutdown records it.
      ExecutionCountStore.recordExecution("Late", 1);

      ReportGenerator.generateHtmlReport(reportPath, sourceRoot.toString(), false);
      assertEquals(
          0,
          embeddedCount(html, "Late.java"),
          "an unforced re-flush leaves the embed behind - this is the bug the shutdown hook forces past");
      assertEquals(
          initialHtml,
          Files.readString(html),
          "the initial report must not be rewritten while the run is live");
      assertEquals(
          initialGeneratedAt,
          new ObjectMapper().readTree(embeddedPayload(html)).path("generatedAt").asLong(),
          "the initial report timestamp must remain fixed throughout the run");
      JsonNode sidecar =
          new ObjectMapper().readTree(Files.readString(outputDir.resolve("report.json")));
      assertEquals(
          1,
          countsFor(sidecar, "Late.java"),
          "while the sibling JSON already has the final counts");

      Thread.sleep(10L);
      ReportGenerator.generateHtmlReport(reportPath, sourceRoot.toString(), false, true, true);
      assertEquals(
          1,
          embeddedCount(html, "Late.java"),
          "a forced render must carry the final counts, so nothing shifts under the reader on load");
      JsonNode finalPayload = new ObjectMapper().readTree(embeddedPayload(html));
      assertEquals("FINAL", finalPayload.path("snapshotState").asText());
      assertTrue(
          finalPayload.path("generatedAt").asLong() > initialGeneratedAt,
          "the report timestamp advances only when the run has finished");
    } finally {
      deleteRecursive(outputDir.toFile());
      deleteRecursive(sourceRoot.toFile());
    }
  }

  /** Total hits the embedded payload records for one file, by path suffix. */
  private static int embeddedCount(Path htmlPath, String fileSuffix) throws IOException {
    return countsFor(new ObjectMapper().readTree(embeddedPayload(htmlPath)), fileSuffix);
  }

  private static int countsFor(JsonNode payload, String fileSuffix) {
    for (JsonNode file : payload.path("files")) {
      if (!file.path("path").asText().endsWith(fileSuffix)) continue;
      int total = 0;
      for (JsonNode count : file.path("counts")) total += count.asInt();
      return total;
    }
    return -1;
  }

  private static String embeddedPayload(Path htmlPath) throws IOException {
    String htmlContent = Files.readString(htmlPath);
    Matcher m = Pattern.compile("window\\.REPORT_DATA = \"([^\"]+)\"").matcher(htmlContent);
    assertTrue(m.find(), "Compressed data not found in HTML");
    try (GZIPInputStream gis =
        new GZIPInputStream(new ByteArrayInputStream(Base64.getDecoder().decode(m.group(1))))) {
      return new String(gis.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  private static void assertHtmlContainsData(Path htmlPath, String expectedContent)
      throws IOException {
    String htmlContent = Files.readString(htmlPath);
    Matcher m = Pattern.compile("window\\.REPORT_DATA = \"([^\"]+)\"").matcher(htmlContent);
    assertTrue(m.find(), "Compressed data not found in HTML");
    byte[] decoded = Base64.getDecoder().decode(m.group(1));
    String uncompressed;
    try (GZIPInputStream gis = new GZIPInputStream(new ByteArrayInputStream(decoded))) {
      uncompressed = new String(gis.readAllBytes(), StandardCharsets.UTF_8);
    }
    assertTrue(
        uncompressed.contains(expectedContent),
        "Uncompressed data does not contain " + expectedContent);
  }

  /**
   * Two projects hold the same path. The counts belong to the copy the class was loaded from, not
   * to whichever source root happens to be listed first.
   */
  @Test
  void countsGoToTheProjectTheClassWasLoadedFrom() throws IOException {
    Path firstRoot = Files.createTempDirectory("origin-one");
    Path secondRoot = Files.createTempDirectory("origin-two");
    try {
      Files.writeString(firstRoot.resolve("Shared.java"), "public class Shared {}");
      Files.writeString(secondRoot.resolve("Shared.java"), "public class Shared {}");
      String secondProject = secondRoot.getFileName().toString();
      ExecutionCountStore.recordClassProject("Shared", secondProject);
      ExecutionCountStore.recordExecution("Shared", 1);

      List<FileData> data =
          ReportGenerator.collectData(firstRoot + File.pathSeparator + secondRoot, false);

      FileData counted =
          data.stream()
              .filter(file -> "Shared.java".equals(file.getPath()) && !file.getCounts().isEmpty())
              .findFirst()
              .orElseThrow();
      assertEquals(secondProject, counted.getProject());
      assertEquals(
          1,
          data.stream()
              .filter(file -> "Shared.java".equals(file.getPath()) && !file.getCounts().isEmpty())
              .count(),
          "only the loaded copy carries counts");
    } finally {
      deleteRecursive(firstRoot.toFile());
      deleteRecursive(secondRoot.toFile());
    }
  }

  /** A file carries its top-level type's access flags, whether or not anything in it ran. */
  @Test
  void filesCarryTheirTopLevelClassAccess() throws IOException {
    Path root = Files.createTempDirectory("class-access");
    try {
      Files.writeString(root.resolve("Shape.java"), "public interface Shape {}");
      Files.writeString(root.resolve("Circle.java"), "public class Circle {}");
      ExecutionCountStore.recordClassAccess("Shape", 0x0601);
      ExecutionCountStore.recordClassAccess("Shape$Nested", 0x0001);
      ExecutionCountStore.recordExecution("Circle", 1);

      List<FileData> data = ReportGenerator.collectData(root.toString(), false);

      FileData shape =
          data.stream().filter(f -> "Shape.java".equals(f.getPath())).findFirst().orElseThrow();
      FileData circle =
          data.stream().filter(f -> "Circle.java".equals(f.getPath())).findFirst().orElseThrow();
      assertEquals(0x0601, shape.getClassAccess());
      assertNull(circle.getClassAccess());
    } finally {
      deleteRecursive(root.toFile());
    }
  }
}
