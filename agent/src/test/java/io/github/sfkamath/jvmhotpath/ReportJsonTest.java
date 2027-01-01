package io.github.sfkamath.jvmhotpath;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.sfkamath.jvmhotpath.report.DeltaPayload;
import io.github.sfkamath.jvmhotpath.report.FileData;
import io.github.sfkamath.jvmhotpath.report.ReportPayload;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReportJsonTest {
  private static final ObjectMapper JACKSON = new ObjectMapper();
  private static final long LARGE_COUNT = 9_007_199_254_740_993L;

  @Test
  void snapshotAndDeltaMatchTheJacksonWireShape(@TempDir Path directory) throws Exception {
    FileData file =
        new FileData("Example.java", Map.of(7, LARGE_COUNT), "line\n", "demo", "checksum");
    file.setInstrumentedLineNumbers(Set.of(7));
    file.setInstrumentedLines(1);
    file.setCoveredLines(1);
    file.setCoveragePct(1.0);
    ReportPayload snapshot = new ReportPayload(10, List.of(file));

    String snapshotJson = ReportJson.encodeSnapshot(snapshot);
    assertEquals(
        JACKSON.readTree(JACKSON.writeValueAsBytes(snapshot)), JACKSON.readTree(snapshotJson));
    Path saved = Files.writeString(directory.resolve("snapshot.json"), snapshotJson);
    ReportPayload restored = ReportJson.readSnapshot(saved);
    assertEquals(file.getCounts(), restored.files.get(0).getCounts());

    DeltaPayload delta =
        new DeltaPayload(2, "run", LARGE_COUNT, 11, false, null, List.of(file), null);
    String json = ReportJson.encodeDelta(delta);
    assertEquals(JACKSON.readTree(JACKSON.writeValueAsBytes(delta)), JACKSON.readTree(json));
    assertTrue(ReportJson.matchesDelta(json, delta.runId, delta.sequence));
  }
}
