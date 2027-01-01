package io.github.sfkamath.jvmhotpath.report;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/**
 * Versioned enabled-feature and compatibility contract for a cumulative payload.
 *
 * <p>Consumers use it to distinguish disabled data from measured zero. Append writers additionally
 * require compatible schema, scope, and inventory before folding contributions.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public final class MeasurementData {

  /** Measurement contract schema version. */
  public final int schemaVersion;

  /** JVM run that produced this payload. */
  public final String runId;

  /** Normalized package prefixes included by instrumentation. */
  public final List<String> includePackages;

  /** Normalized package prefixes excluded by instrumentation. */
  public final List<String> excludePackages;

  /** Non-reversible fingerprint of the inventory classpath identity. */
  public final String inventoryFingerprint;

  /** Creates the complete feature-state and compatibility descriptor for one run. */
  @JsonCreator
  public MeasurementData(
      @JsonProperty("schemaVersion") int schemaVersion,
      @JsonProperty("runId") String runId,
      @JsonProperty("includePackages") List<String> includePackages,
      @JsonProperty("excludePackages") List<String> excludePackages,
      @JsonProperty("inventoryFingerprint") String inventoryFingerprint) {
    this.schemaVersion = schemaVersion;
    this.runId = runId;
    this.includePackages = includePackages == null ? List.of() : List.copyOf(includePackages);
    this.excludePackages = excludePackages == null ? List.of() : List.copyOf(excludePackages);
    this.inventoryFingerprint = inventoryFingerprint;
  }
}
