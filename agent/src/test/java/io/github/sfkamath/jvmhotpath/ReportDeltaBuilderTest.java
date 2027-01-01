package io.github.sfkamath.jvmhotpath;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import io.github.sfkamath.jvmhotpath.report.DeltaPayload;
import io.github.sfkamath.jvmhotpath.report.FileData;
import io.github.sfkamath.jvmhotpath.report.MeasurementData;
import io.github.sfkamath.jvmhotpath.report.ReportPayload;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ReportDeltaBuilderTest {

  @Test
  void deltaFileCarriesIncrementsAndMetadataButNeverSource() {
    FileData previousFile = fileData(Map.of(7, 2L));
    FileData currentFile = fileData(Map.of(7, 5L));
    ReportPayload previous = payload(previousFile, 100L);
    ReportPayload current = payload(currentFile, 200L);

    DeltaPayload delta = ReportDeltaBuilder.buildDelta(previous, current, 2L);

    assertEquals(1, delta.files.size());
    FileData deltaFile = delta.files.get(0);
    assertEquals(Map.of(7, 3L), deltaFile.getCounts(), "Counts should remain flush increments");
    assertNull(deltaFile.getContent());
    assertEquals(Set.of(7, 8, 9), deltaFile.getInstrumentedLineNumbers());
    assertEquals(3, deltaFile.getInstrumentedLines());
    assertEquals(1, deltaFile.getCoveredLines());
    assertEquals(1.0 / 3.0, deltaFile.getCoveragePct());
    assertEquals(1, deltaFile.getClassAccess());
  }

  @Test
  void linesThatTurnOutUnmeasuredAreSentWithoutAnyNewHits() {
    FileData before = fileData(Map.of(7, 2L));
    FileData after = fileData(Map.of(7, 2L));
    after.measure(Set.of(7, 8, 9), Set.of(9));

    DeltaPayload delta =
        ReportDeltaBuilder.buildDelta(payload(before, 100L), payload(after, 200L), 2L);
    DeltaPayload unchanged =
        ReportDeltaBuilder.buildDelta(payload(after, 200L), payload(after, 300L), 3L);

    assertEquals(Map.of(), delta.files.get(0).getCounts());
    assertEquals(Set.of(9), delta.files.get(0).getUnmeasuredLineNumbers());
    assertEquals(List.of(), unchanged.files);
  }

  private FileData fileData(Map<Integer, Long> counts) {
    FileData file =
        new FileData(
            "example/Example.java",
            counts,
            "package example;\nclass Example {}",
            "example-project",
            "sum");
    file.setInstrumentedLineNumbers(Set.of(7, 8, 9));
    file.setInstrumentedLines(3);
    file.setCoveredLines(1);
    file.setCoveragePct(1.0 / 3.0);
    file.setClassAccess(1);
    return file;
  }

  private ReportPayload payload(FileData file, long generatedAt) {
    MeasurementData measurements = new MeasurementData(2, "test-run", List.of(), List.of(), null);
    return new ReportPayload(
        generatedAt, List.of(file), List.of(), measurements, "LIVE", null, null, null);
  }
}
