package io.github.sfkamath.jvmhotpath.it;

import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.sfkamath.jvmhotpath.ReportGenerator;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.dizitart.no2.Nitrite;
import org.dizitart.no2.NitriteBuilder;
import org.dizitart.no2.collection.Document;
import org.dizitart.no2.collection.NitriteCollection;
import org.dizitart.no2.index.IndexOptions;
import org.dizitart.no2.index.IndexType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NitriteAgentIT {

  private static final Logger LOGGER = Logger.getLogger(NitriteAgentIT.class.getName());

  @TempDir Path tempDir;

  @Test
  void testAgentInstrumentsNitriteLibrary() throws Exception {
    NitriteBuilder builder = Nitrite.builder();
    try (Nitrite db = builder.openOrCreate()) {
      NitriteCollection collection = db.getCollection("test");

      collection.createIndex(IndexOptions.indexOptions(IndexType.UNIQUE), "name");
      collection.createIndex(IndexOptions.indexOptions(IndexType.NON_UNIQUE), "age");
      collection.createIndex(IndexOptions.indexOptions(IndexType.UNIQUE), "name", "age");

      for (int i = 0; i < 100; i++) {
        collection.insert(Document.createDocument("name", "user" + i).put("age", i % 50));
      }

      for (int i = 0; i < 50; i++) {
        collection.find().toList();
      }
    }

    Path reportDirectory =
        Path.of(System.getProperty("jvmHotpathTestReportDirectory", "target/site/jvm-hotpath"));
    Path htmlReport = reportDirectory.resolve("execution-report.html");
    String sourcePath = System.getProperty("jvmHotpathTestSourcepath", "");
    ReportGenerator.generateHtmlReport(htmlReport.toString(), sourcePath, false, true);

    Path jsonReport = reportDirectory.resolve("execution-report.json");
    assertTrue(Files.exists(jsonReport), "Report JSON should exist");

    String json = Files.readString(jsonReport);

    long indexManagerCount = maxCountForFile(json, "IndexManager.java");
    long docIndexWriterCount = maxCountForFile(json, "DocumentIndexWriter.java");

    LOGGER.info("IndexManager max count: " + indexManagerCount);
    LOGGER.info("DocumentIndexWriter max count: " + docIndexWriterCount);

    assertTrue(json.contains("IndexManager.java"), "IndexManager.java should be in the report");
    assertTrue(
        indexManagerCount > 0,
        "IndexManager should have recorded counts, but was " + indexManagerCount);

    assertTrue(
        json.contains("DocumentIndexWriter.java"),
        "DocumentIndexWriter.java should be in the report");
    assertTrue(
        docIndexWriterCount > 0,
        "DocumentIndexWriter should have recorded counts, but was " + docIndexWriterCount);

    // The exclusions file marks DocumentUtils, which Nitrite runs on every write. Its source is
    // still
    // listed (every file on the sourcepath is), but it was never instrumented.
    assertTrue(
        maxCountForFile(json, "DocumentUtils.java") <= 0,
        "DocumentUtils is excluded by the exclusions file and must have no counts.");
  }

  private static long maxCountForFile(String json, String fileName) {
    Pattern filePattern =
        Pattern.compile(
            "\"path\"\\s*:\\s*\"[^\"]*"
                + Pattern.quote(fileName)
                + "\".*?\"counts\"\\s*:\\s*\\{(.*?)\\}",
            Pattern.DOTALL);
    Matcher fileMatcher = filePattern.matcher(json);
    long max = -1;
    while (fileMatcher.find()) {
      String countsBody = fileMatcher.group(1);
      Matcher valueMatcher = Pattern.compile(":\\s*(\\d+)").matcher(countsBody);
      while (valueMatcher.find()) {
        long value = Long.parseLong(valueMatcher.group(1));
        if (value > max) {
          max = value;
        }
      }
    }
    return max;
  }
}
