package io.github.sfkamath.jvmhotpath.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.sfkamath.jvmhotpath.ReportGenerator;
import io.github.sfkamath.jvmhotpath.sample.SampleApp;
import java.io.ByteArrayInputStream;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = SampleApp.class,
    properties = "spring.main.banner-mode=off")
class SpringBootAgentIT {

  @LocalServerPort private int port;

  @Autowired private TestRestTemplate restTemplate;

  @Test
  void testAgentInstrumentsSpringBootApp() throws Exception {
    assertTrue(hasJvmHotpathAgentAttached(), "The build must attach the Hotpath agent");

    // 1. Call the REST endpoint several times
    for (int i = 0; i < 50; i++) {
      String response =
          restTemplate.getForObject("http://localhost:" + port + "/hello", String.class);
      assertEquals("Hello from Spring Boot!", response);
    }

    // 2. Generate a fresh report immediately to avoid timing-based polling.
    Path reportDirectory =
        Path.of(System.getProperty("jvmHotpathTestReportDirectory", "target/site/jvm-hotpath"));
    Path htmlReport = reportDirectory.resolve("execution-report.html");
    Path sourceRoot = Path.of("src/main/java").toAbsolutePath().normalize();
    ReportGenerator.generateHtmlReport(htmlReport.toString(), sourceRoot.toString(), false, true);

    // 3. Parse and verify counts
    Path jsonReport = reportDirectory.resolve("execution-report.json");
    assertTrue(Files.exists(jsonReport), "Report JSON should exist at " + jsonReport);
    String json = Files.readString(jsonReport);

    assertTrue(json.contains("GreetingService.java"), "GreetingService should be present.");
    long serviceMaxCount = maxCountForFile(json, "GreetingService.java");
    assertTrue(
        serviceMaxCount >= 50,
        "Expected GreetingService to reach 50+ executions. Max count was " + serviceMaxCount);

    // The exclusions option marks GreetingController, which served every request above. Its source
    // file is still listed (every file on the sourcepath is), but it was never instrumented.
    assertTrue(
        maxCountForFile(json, "GreetingController.java") <= 0,
        "GreetingController is excluded by the exclusions file and must have no counts.");

    // 4. The embed a reader opens must agree with the JSON the viewer polls.
    assertEmbedMatchesSidecar(htmlReport, jsonReport, "GreetingService.java");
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

  private static boolean hasJvmHotpathAgentAttached() {
    return ManagementFactory.getRuntimeMXBean().getInputArguments().stream()
        .anyMatch(arg -> arg.startsWith("-javaagent:") && arg.contains("jvm-hotpath"));
  }

  /**
   * The page a reader opens must describe the same run as the sidecar it polls. The HTML embeds a
   * payload and the viewer then fetches the sibling JSON, so if the two disagree the report loads
   * stale and visibly rewrites itself a poll later - which is what happens when the HTML is
   * rendered once per JVM and the JSON keeps being rewritten underneath it.
   */
  private static void assertEmbedMatchesSidecar(Path htmlReport, Path jsonReport, String fileName)
      throws Exception {
    String embedded = embeddedPayload(htmlReport);
    String json = Files.readString(jsonReport);

    assertEquals(
        generatedAt(json),
        generatedAt(embedded),
        "the embedded payload and the sibling JSON must describe the same flush");
    assertEquals(
        maxCountForFile(json, fileName),
        maxCountForFile(embedded, fileName),
        "the embedded counts for " + fileName + " must match the ones the viewer will poll");
  }

  /** The gzipped, base64 payload the report inlines for its first render. */
  private static String embeddedPayload(Path htmlReport) throws Exception {
    Matcher m =
        Pattern.compile("window\\.REPORT_DATA = \"([^\"]+)\"")
            .matcher(Files.readString(htmlReport));
    assertTrue(m.find(), "Compressed data not found in " + htmlReport);
    try (GZIPInputStream gis =
        new GZIPInputStream(new ByteArrayInputStream(Base64.getDecoder().decode(m.group(1))))) {
      return new String(gis.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  private static long generatedAt(String payload) {
    Matcher m = Pattern.compile("\"generatedAt\"\\s*:\\s*(\\d+)").matcher(payload);
    assertTrue(m.find(), "payload carries no generatedAt");
    return Long.parseLong(m.group(1));
  }
}
