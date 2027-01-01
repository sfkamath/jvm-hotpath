package io.github.sfkamath.jvmhotpath.report;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.github.sfkamath.jvmhotpath.ProjectGraph;
import java.util.List;
import java.util.Map;

/** The cumulative snapshot: every source file with its counts, as of one flush. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public final class ReportPayload {

  public final long generatedAt;

  /**
   * {@code LIVE} while independent counter snapshots may be transiently skewed; {@code FINAL} only
   * after application work quiesces and the final-boundary invariants pass.
   */
  public final String snapshotState;

  public final List<FileData> files;

  /** Package prefixes excluded from instrumentation by the build that produced this report. */
  public final List<String> excludedPackages;

  /** Explicit enabled-metric and compatibility descriptor. */
  public final MeasurementData measurements;

  /**
   * The highest delta sequence per contributing run that is already folded into these counts. A
   * viewer uses it to tell which increments this snapshot has absorbed, so a delta it already
   * contains is skipped rather than applied twice.
   */
  public final Map<String, Long> deltaWatermarks;

  /**
   * Final-boundary invariants that did not hold, or null when the boundary was not checked. Present
   * and non-empty means the counts were still written; only the named optional partitions are
   * unreliable.
   */
  public final List<String> unreconciled;

  /** Build-tool dependency DAG, when the Maven or Gradle plugin supplied one. */
  public final ProjectGraph projectGraph;

  /**
   * A deltas-only base's SHA-256 over the sorted {@code project|path|checksum} of its files; a JVM
   * shares the base only when its own sources hash to the same value. Null in every other payload.
   */
  public final String sourceFingerprint;

  /** Classes loaded in scope and how many were measured; null in reports that predate it. */
  public final ClassLoads classLoads;

  public ReportPayload(long generatedAt, List<FileData> files) {
    this(generatedAt, files, List.of(), null, "LIVE", null, null, null);
  }

  public ReportPayload(long generatedAt, List<FileData> files, List<String> excludedPackages) {
    this(generatedAt, files, excludedPackages, null, "LIVE", null, null, null);
  }

  /** Creates a cumulative payload carrying its delta watermarks and reconciliation findings. */
  public ReportPayload(
      long generatedAt,
      List<FileData> files,
      List<String> excludedPackages,
      MeasurementData measurements,
      String snapshotState,
      Map<String, Long> deltaWatermarks,
      List<String> unreconciled,
      ProjectGraph projectGraph) {
    this(
        generatedAt,
        files,
        excludedPackages,
        measurements,
        snapshotState,
        deltaWatermarks,
        unreconciled,
        projectGraph,
        null,
        null);
  }

  /**
   * Creates any payload, including a deltas-only base with its source fingerprint and class loads.
   */
  @JsonCreator
  public ReportPayload(
      @JsonProperty("generatedAt") long generatedAt,
      @JsonProperty("files") List<FileData> files,
      @JsonProperty("excludedPackages") List<String> excludedPackages,
      @JsonProperty("measurements") MeasurementData measurements,
      @JsonProperty("snapshotState") String snapshotState,
      @JsonProperty("deltaWatermarks") Map<String, Long> deltaWatermarks,
      @JsonProperty("unreconciled") List<String> unreconciled,
      @JsonProperty("projectGraph") ProjectGraph projectGraph,
      @JsonProperty("sourceFingerprint") String sourceFingerprint,
      @JsonProperty("classLoads") ClassLoads classLoads) {
    this.generatedAt = generatedAt;
    this.snapshotState = snapshotState == null ? "LIVE" : snapshotState;
    this.files = files == null ? List.of() : List.copyOf(files);
    this.excludedPackages = excludedPackages == null ? List.of() : List.copyOf(excludedPackages);
    this.measurements = measurements;
    this.deltaWatermarks = deltaWatermarks == null ? null : Map.copyOf(deltaWatermarks);
    this.unreconciled = unreconciled == null ? null : List.copyOf(unreconciled);
    this.projectGraph = projectGraph;
    this.sourceFingerprint = sourceFingerprint;
    this.classLoads = classLoads;
  }
}
