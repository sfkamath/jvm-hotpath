package io.github.sfkamath.jvmhotpath.sample;

import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.sfkamath.jvmhotpath.ReportGenerator;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.web.client.RestTemplate;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AccumulationIT {

  @org.springframework.boot.test.web.server.LocalServerPort private int port;
  private RestTemplate restTemplate = new RestTemplate();

  @Test
  void writesReportWithChecksums() throws Exception {
    restTemplate.getForObject("http://localhost:" + port + "/hello", String.class);
    Path reportDirectory =
        Path.of(System.getProperty("jvmHotpathTestReportDirectory", "target/site/jvm-hotpath"));
    Path htmlReport = reportDirectory.resolve("execution-report.html");
    Path sourceRoot = Path.of("src/main/java").toAbsolutePath().normalize();
    ReportGenerator.generateHtmlReport(htmlReport.toString(), sourceRoot.toString(), false, true);
    String content = Files.readString(reportDirectory.resolve("execution-report.json"));
    assertTrue(content.contains("\"checksum\""), "Report should contain checksums");
  }
}
