package io.github.sfkamath.jvmhotpath.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class FileDataTest {

  @Test
  void uncountedLinesAreOutsideTheCoverageFigures() {
    FileData file = file(Map.of(1, 5L, 99, 3L));

    file.measure(Set.of(1, 2, 3, 4), Set.of(3, 4));

    assertEquals(Set.of(1, 2), file.getInstrumentedLineNumbers());
    assertEquals(Set.of(3, 4), file.getUnmeasuredLineNumbers());
    assertEquals(2, file.getInstrumentedLines());
    assertEquals(1, file.getCoveredLines());
    assertEquals(0.5, file.getCoveragePct());
  }

  @Test
  void aHitShowsAnotherCopyOfTheClassWasMeasured() {
    FileData file = file(Map.of(3, 1L));

    file.measure(Set.of(3, 4), Set.of(3, 4));

    assertEquals(Set.of(3), file.getInstrumentedLineNumbers());
    assertEquals(Set.of(4), file.getUnmeasuredLineNumbers());
  }

  @Test
  void aFileWithNothingMeasuredHasNoPercentage() {
    FileData file = file(Map.of());

    file.measure(Set.of(1), Set.of(1));

    assertEquals(0, file.getInstrumentedLines());
    assertNull(file.getCoveragePct());
  }

  private static FileData file(Map<Integer, Long> counts) {
    return new FileData("example/Example.java", counts, null, "example");
  }
}
