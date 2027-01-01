package io.github.sfkamath.jvmhotpath.report;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/**
 * One idempotently sequenced increment between cumulative report snapshots.
 *
 * <p>Every counter in this payload is an increment, not a replacement. A consumer applies a delta
 * only when its {@link #sequence} immediately follows the last sequence seen for {@link #runId}; a
 * gap requires reloading the cumulative JSON snapshot.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public final class DeltaPayload {

  /** Delta envelope schema version. */
  public final int schemaVersion;

  /** JVM run that emitted this stream event. */
  public final String runId;

  /** Monotonically increasing sequence within one run and output stream. */
  public final long sequence;

  /** Wall-clock generation time of the cumulative snapshot that produced this delta. */
  public final long generatedAt;

  /** True when at least one cumulative counter moved backwards and the consumer must resync. */
  public final boolean reset;

  /** Measurement contract that gives absence and zero distinct meanings. */
  public final MeasurementData measurements;

  /** Per-line increments. */
  public final List<FileData> files;

  /**
   * Where this record sits in its JVM's life in a deltas-only journal: {@code START}, {@code LIVE}
   * or {@code FINAL}; null, and omitted, in every other mode.
   */
  public final String state;

  /** Creates one complete delta envelope. */
  public DeltaPayload(
      int schemaVersion,
      String runId,
      long sequence,
      long generatedAt,
      boolean reset,
      MeasurementData measurements,
      List<FileData> files,
      String state) {
    this.schemaVersion = schemaVersion;
    this.runId = runId;
    this.sequence = sequence;
    this.generatedAt = generatedAt;
    this.reset = reset;
    this.measurements = measurements;
    this.files = files == null ? List.of() : List.copyOf(files);
    this.state = state;
  }

  /** Payload discriminator used by the browser and stream consumers. */
  @JsonProperty("kind")
  public String getKind() {
    return "delta";
  }

  /** Returns whether this event contains at least one changing measurement or reset. */
  public boolean hasChanges() {
    return reset || !files.isEmpty();
  }
}
