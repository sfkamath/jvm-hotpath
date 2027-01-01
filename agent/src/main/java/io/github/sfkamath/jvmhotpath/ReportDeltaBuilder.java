package io.github.sfkamath.jvmhotpath;

import io.github.sfkamath.jvmhotpath.report.DeltaPayload;
import io.github.sfkamath.jvmhotpath.report.FileData;
import io.github.sfkamath.jvmhotpath.report.ReportPayload;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Calculates per-run increments and counter-reset signals between cumulative snapshots. */
final class ReportDeltaBuilder {
  /** Builds per-line increments between two snapshots of this JVM. */
  static DeltaPayload buildDelta(ReportPayload previous, ReportPayload current, long sequence) {
    return buildDelta(previous, current, sequence, null);
  }

  /** Builds per-line increments carrying a deltas-only lifecycle state. */
  static DeltaPayload buildDelta(
      ReportPayload previous, ReportPayload current, long sequence, String lifecycle) {
    DeltaState state = new DeltaState();
    List<FileData> files =
        diffFiles(previous == null ? null : previous.files, current.files, state);
    return new DeltaPayload(
        2,
        current.measurements.runId,
        sequence,
        current.generatedAt,
        state.reset,
        current.measurements,
        files,
        lifecycle);
  }

  /** Calculates per-line increments while retaining project/path identity. */
  private static List<FileData> diffFiles(
      List<FileData> previous, List<FileData> current, DeltaState state) {
    Map<String, FileData> before = new HashMap<>();
    if (previous != null) {
      previous.forEach(
          file -> before.put(SourceIdentity.reportKey(file.getProject(), file.getPath()), file));
    }
    List<FileData> result = new ArrayList<>();
    if (current == null) {
      return result;
    }
    for (FileData file : current) {
      FileData old = before.get(SourceIdentity.reportKey(file.getProject(), file.getPath()));
      Map<Integer, Long> increments = new HashMap<>();
      file.getCounts()
          .forEach((line, value) -> {
            long delta =
                delta(value, old == null ? 0L : old.getCounts().getOrDefault(line, 0L), state);
            if (delta != 0L) {
              increments.put(line, delta);
            }
          });
      boolean measuredAlike =
          Objects.equals(
              old == null ? null : old.getUnmeasuredLineNumbers(), file.getUnmeasuredLineNumbers());
      if (!increments.isEmpty() || !measuredAlike) {
        FileData deltaFile =
            new FileData(
                file.getPath(),
                increments,
                null, // a delta carries counts, never source
                file.getProject(),
                file.getChecksum());
        deltaFile.setClassAccess(file.getClassAccess());
        deltaFile.setInstrumentedLines(file.getInstrumentedLines());
        deltaFile.setInstrumentedLineNumbers(file.getInstrumentedLineNumbers());
        deltaFile.setUnmeasuredLineNumbers(file.getUnmeasuredLineNumbers());
        deltaFile.setUnmeasuredReason(file.getUnmeasuredReason());
        deltaFile.setCoveredLines(file.getCoveredLines());
        deltaFile.setCoveragePct(file.getCoveragePct());
        result.add(deltaFile);
      }
    }
    return result;
  }

  /**
   * Returns an increment and marks a backwards counter as requiring cumulative resynchronization.
   */
  private static long delta(long current, long previous, DeltaState state) {
    if (current >= previous) {
      return current - previous;
    }
    state.reset = true;
    return current;
  }

  /** Mutable reset flag shared by the independent delta-section builders. */
  private static final class DeltaState {
    private boolean reset;
  }

  private ReportDeltaBuilder() {}
}
