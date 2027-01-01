package io.github.sfkamath.jvmhotpath.report;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** One source file in the report: its content, its per-line counts, and its coverage summary. */
public class FileData {

  private String path;
  private Map<Integer, Long> counts;
  private String content;
  private String project;
  private String checksum;
  private Integer instrumentedLines;
  private Integer coveredLines;
  private Double coveragePct;

  /** Access flags of the top-level type the file declares; the report picks its file icon. */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  private Integer classAccess;

  /**
   * The instrumentable line numbers themselves, not just their count. Persisted so a later JVM
   * appending to this report can seed the inventory back; the count alone cannot be merged, because
   * the numerator has to intersect executed lines against it.
   */
  private Set<Integer> instrumentedLineNumbers;

  /** Null when every inventoried line was measured, which keeps the field out of the JSON. */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  private Set<Integer> unmeasuredLineNumbers;

  /** Why the unmeasured lines were not measured; null when there are none. */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  private String unmeasuredReason;

  public FileData() {}

  public FileData(String path, Map<Integer, Long> counts, String content, String project) {
    this(path, counts, content, project, null);
  }

  public FileData(
      String path, Map<Integer, Long> counts, String content, String project, String checksum) {
    this.path = path;
    this.counts = counts == null ? new HashMap<>() : new HashMap<>(counts);
    this.content = content;
    this.project = project == null || project.isBlank() ? "unknown" : project;
    this.checksum = checksum;
  }

  public String getPath() {
    return path;
  }

  public void setPath(String path) {
    this.path = path;
  }

  public Map<Integer, Long> getCounts() {
    return counts == null ? Map.of() : Collections.unmodifiableMap(counts);
  }

  public void setCounts(Map<Integer, Long> counts) {
    this.counts = counts == null ? new HashMap<>() : new HashMap<>(counts);
  }

  public String getContent() {
    return content;
  }

  public void setContent(String content) {
    this.content = content;
  }

  public String getProject() {
    return project;
  }

  public void setProject(String project) {
    this.project = project == null || project.isBlank() ? "unknown" : project;
  }

  public String getChecksum() {
    return checksum;
  }

  public void setChecksum(String checksum) {
    this.checksum = checksum;
  }

  /** Number of distinct lines that were instrumented for this file (coverage denominator). */
  public Integer getInstrumentedLines() {
    return instrumentedLines;
  }

  public void setInstrumentedLines(Integer instrumentedLines) {
    this.instrumentedLines = instrumentedLines;
  }

  /** Number of distinct lines that executed at least once for this file. */
  public Integer getCoveredLines() {
    return coveredLines;
  }

  public void setCoveredLines(Integer coveredLines) {
    this.coveredLines = coveredLines;
  }

  /** Coverage percentage (0.0 to 1.0), or null when there is no instrumented line inventory. */
  public Double getCoveragePct() {
    return coveragePct;
  }

  public void setCoveragePct(Double coveragePct) {
    this.coveragePct = coveragePct;
  }

  public Integer getClassAccess() {
    return classAccess;
  }

  public void setClassAccess(Integer classAccess) {
    this.classAccess = classAccess;
  }

  public Set<Integer> getInstrumentedLineNumbers() {
    return instrumentedLineNumbers == null
        ? Set.of()
        : Collections.unmodifiableSet(instrumentedLineNumbers);
  }

  public void setInstrumentedLineNumbers(Set<Integer> instrumentedLineNumbers) {
    this.instrumentedLineNumbers =
        instrumentedLineNumbers == null ? null : new HashSet<>(instrumentedLineNumbers);
  }

  /**
   * Lines whose class loaded without counters and that no other copy of it was seen to run. They
   * are outside the coverage figures: whether they ran is unknown. Null when there are none.
   */
  public Set<Integer> getUnmeasuredLineNumbers() {
    return unmeasuredLineNumbers == null
        ? null
        : Collections.unmodifiableSet(unmeasuredLineNumbers);
  }

  public void setUnmeasuredLineNumbers(Set<Integer> unmeasuredLineNumbers) {
    this.unmeasuredLineNumbers =
        unmeasuredLineNumbers == null || unmeasuredLineNumbers.isEmpty()
            ? null
            : new HashSet<>(unmeasuredLineNumbers);
  }

  public String getUnmeasuredReason() {
    return unmeasuredReason;
  }

  public void setUnmeasuredReason(String unmeasuredReason) {
    this.unmeasuredReason = unmeasuredReason;
  }

  /**
   * Derives the coverage fields from the counts. A hit proves a line ran, so an uncounted line with
   * hits was measured through another class loader or run.
   *
   * @param inventory every instrumentable line of the file
   * @param uncounted lines of classes that loaded without counters, or null
   */
  public void measure(Set<Integer> inventory, Set<Integer> uncounted) {
    Set<Integer> executed = new HashSet<>();
    getCounts()
        .forEach((line, hits) -> {
          if (hits != null && hits > 0L) executed.add(line);
        });
    Set<Integer> unknown = uncounted == null ? new HashSet<>() : new HashSet<>(uncounted);
    unknown.removeAll(executed);
    Set<Integer> measured = new HashSet<>(inventory);
    measured.removeAll(unknown);
    executed.retainAll(measured);
    setInstrumentedLineNumbers(measured);
    setUnmeasuredLineNumbers(unknown);
    if (unknown.isEmpty()) {
      unmeasuredReason = null;
    }
    instrumentedLines = measured.size();
    coveredLines = executed.size();
    if (measured.isEmpty()) {
      coveragePct = unknown.isEmpty() ? 0.0 : null;
    } else {
      coveragePct = (double) executed.size() / measured.size();
    }
  }
}
