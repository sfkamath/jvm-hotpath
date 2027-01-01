package io.github.sfkamath.jvmhotpath;

import static io.github.sfkamath.jvmhotpath.ReportAppendStore.acquireReportLock;
import static io.github.sfkamath.jvmhotpath.ReportAppendStore.lockTimeoutMillis;
import static io.github.sfkamath.jvmhotpath.ReportJson.readSnapshot;
import static io.github.sfkamath.jvmhotpath.ReportOutput.atomicWrite;
import static io.github.sfkamath.jvmhotpath.ReportOutput.renderReport;

import io.github.sfkamath.jvmhotpath.report.DeltaPayload;
import io.github.sfkamath.jvmhotpath.report.FileData;
import io.github.sfkamath.jvmhotpath.report.MeasurementData;
import io.github.sfkamath.jvmhotpath.report.ReportPayload;
import io.github.sfkamath.jvmhotpath.server.HotpathServer;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;

/**
 * Publishes cumulative report snapshots and sequenced deltas.
 *
 * <p>Append-mode publication is serialized by an inter-process lock and folds replaceable per-run
 * contributions only after their measurement and source contracts are compatible.
 *
 * <p>Delta invariant: a sequence is published once its record is wholly in the journal, and its
 * payload never changes after that. No snapshot or contribution advertises a sequence before then.
 * A failure before the append retries the same sequence with everything since the last published
 * one; a failure after it leaves the sequence published, and the next flush carries on from there.
 * In append mode the contribution is staged before the append and committed after it, so another
 * writer can finish the commit if this one cannot. A writer that cannot get the lock leaves its
 * contribution in a separate deferred file; the next lock holder journals its delta for it, and the
 * writer resumes from that sequence.
 */
public final class ReportGenerator {

  private static final Logger LOGGER = Logger.getLogger(ReportGenerator.class.getName());
  private static final String RUN_ID = UUID.randomUUID().toString();
  private static final int MEASUREMENT_SCHEMA_VERSION = 2;
  private static final String STATE_LIVE = "LIVE";
  private static final String STATE_FINAL = "FINAL";

  /** A deltas-only JVM's first journal record: sequence 0, no counts. */
  private static final String STATE_START = "START";

  /** A deltas-only output's base snapshot: the inventory, every count zero. */
  private static final String STATE_BASE = "BASE";

  /** Serializes report generation without exposing the class monitor to instrumented code. */
  private static final Object REPORT_LOCK = new Object();

  /** Publication state per HTML output, guarded by {@link #REPORT_LOCK}. */
  private static final Map<String, Publication> PUBLICATIONS = new HashMap<>();

  /** What this JVM has published to one report output. */
  private static final class Publication {
    /** This JVM's contribution as of the last journalled delta; counts-only, no contents. */
    ReportPayload source;

    /** Sequence of the last journalled delta. */
    long sequence;

    /** Whether another writer may have journalled for this run, via a deferred contribution. */
    boolean deferred;

    /** Source keys embedded in the HTML, or null before this JVM has rendered it. */
    Set<String> renderedFileKeys;

    /** Whether this JVM has checked the deltas-only base and journalled its START. */
    boolean started;
  }

  /** Immutable configuration; each flush reads one coherent snapshot. */
  private static final AtomicReference<Settings> SETTINGS =
      new AtomicReference<>(Settings.defaults());

  /** Measurement configuration snapshot. Lists are unmodifiable; replaces five loose volatiles. */
  private static final class Settings {
    final boolean append;
    final boolean html;
    final boolean deltasOnly;
    final List<String> includedPackages; // dotted, sorted (compatibility contract)
    final List<String> excludedPackages; // dotted, declaration order (compatibility contract)
    final String inventoryFingerprint;
    final ProjectGraph projectGraph;

    private Settings(
        boolean append,
        boolean html,
        boolean deltasOnly,
        List<String> includedPackages,
        List<String> excludedPackages,
        String inventoryFingerprint,
        ProjectGraph projectGraph) {
      this.append = append;
      this.html = html;
      this.deltasOnly = deltasOnly;
      this.includedPackages = includedPackages;
      this.excludedPackages = excludedPackages;
      this.inventoryFingerprint = inventoryFingerprint;
      this.projectGraph = projectGraph;
    }

    static Settings defaults() {
      return new Settings(false, true, false, List.of(), List.of(), "", null);
    }

    Settings withMeasurement(
        boolean newAppend, List<String> includes, List<String> excludes, String fingerprint) {
      return new Settings(
          newAppend, html, deltasOnly, includes, excludes, fingerprint, projectGraph);
    }

    Settings withExcludedPackages(List<String> excludes) {
      return new Settings(
          append, html, deltasOnly, includedPackages, excludes, inventoryFingerprint, projectGraph);
    }

    Settings withAppend(boolean enabled) {
      return new Settings(
          enabled,
          html,
          deltasOnly,
          includedPackages,
          excludedPackages,
          inventoryFingerprint,
          projectGraph);
    }

    Settings withHtml(boolean enabled) {
      return new Settings(
          append,
          enabled,
          deltasOnly,
          includedPackages,
          excludedPackages,
          inventoryFingerprint,
          projectGraph);
    }

    Settings withDeltasOnly(boolean enabled) {
      return new Settings(
          append,
          html,
          enabled,
          includedPackages,
          excludedPackages,
          inventoryFingerprint,
          projectGraph);
    }

    Settings withProjectGraph(ProjectGraph graph) {
      return new Settings(
          append,
          html,
          deltasOnly,
          includedPackages,
          excludedPackages,
          inventoryFingerprint,
          graph);
    }
  }

  /** Loads the build-tool dependency graph that should accompany generated reports. */
  public static void setProjectGraphPath(String graphPath) {
    ProjectGraph graph = null;
    if (graphPath != null && !graphPath.isBlank()) {
      try {
        graph = ProjectGraph.read(Path.of(graphPath));
      } catch (Exception e) {
        LOGGER.log(Level.WARNING, "Could not read project graph: " + graphPath, e);
      }
    }
    ProjectGraph resolved = graph;
    SETTINGS.updateAndGet(s -> s.withProjectGraph(resolved));
  }

  /**
   * Chooses whether flushes render the HTML page. When off, the JSON, JSONP and delta files are
   * still written and the run contributions keep their source, so the page can be rendered after
   * the run by {@link #renderFromRuns(String)}.
   */
  public static void setHtmlReport(boolean enabled) {
    SETTINGS.updateAndGet(s -> s.withHtml(enabled));
  }

  /**
   * Chooses deltas-only publication: the output's zero-count base snapshot is written once and
   * every flush only appends this JVM's delta, so parallel JVMs never merge or rewrite shared
   * files.
   */
  public static void setDeltasOnly(boolean enabled) {
    SETTINGS.updateAndGet(s -> s.withDeltasOnly(enabled));
  }

  /**
   * Switches append mode alone, keeping every other measurement setting the agent configured;
   * {@link #setMeasurementSettings} replaces them all.
   */
  public static void setAppend(boolean enabled) {
    SETTINGS.updateAndGet(s -> s.withAppend(enabled));
  }

  /** Sets the package prefixes to advertise in the report; called by the agent at startup. */
  public static void setExcludedPackages(List<String> packages) {
    List<String> excludes = normalizeExcludes(packages);
    SETTINGS.updateAndGet(s -> s.withExcludedPackages(excludes));
  }

  /** Sets the append mode and the inputs that decide whether two runs may be folded together. */
  public static void setMeasurementSettings(
      boolean append, List<String> includes, List<String> excludes, String inventoryClassPath) {
    List<String> normalizedIncludes = normalizeIncludes(includes);
    List<String> normalizedExcludes = normalizeExcludes(excludes);
    String fingerprint =
        ReportSourceCollector.calculateChecksum(
            inventoryClassPath == null ? "" : inventoryClassPath);
    SETTINGS.updateAndGet(
        s -> s.withMeasurement(append, normalizedIncludes, normalizedExcludes, fingerprint));
  }

  private static List<String> normalizeExcludes(List<String> packages) {
    if (packages == null) {
      return List.of();
    }
    return packages.stream()
        .filter(p -> p != null && !p.isBlank())
        .map(p -> p.trim().replace('/', '.'))
        .collect(Collectors.toUnmodifiableList());
  }

  private static List<String> normalizeIncludes(List<String> packages) {
    if (packages == null) {
      return List.of();
    }
    return packages.stream()
        .filter(p -> p != null && !p.isBlank())
        .map(p -> p.trim().replace('/', '.'))
        .sorted()
        .collect(Collectors.toUnmodifiableList());
  }

  private static MeasurementData measurementData(Settings s) {
    return new MeasurementData(
        MEASUREMENT_SCHEMA_VERSION,
        RUN_ID,
        s.includedPackages,
        s.excludedPackages,
        s.inventoryFingerprint);
  }

  /** Generates the report from current memory state. */
  public static void generateHtmlReport(String outputPath, String sourcePath, boolean verbose)
      throws IOException {
    generateHtmlReport(outputPath, sourcePath, verbose, false, false);
  }

  /** Generates the report, serializing append-mode aggregation through an inter-process lock. */
  public static void generateHtmlReport(
      String outputPath, String sourcePath, boolean verbose, boolean forceOverwrite)
      throws IOException {
    generateHtmlReport(outputPath, sourcePath, verbose, forceOverwrite, false);
  }

  /**
   * Generates a report at either the live, concurrently changing boundary or the final quiescent
   * boundary used during JVM shutdown.
   *
   * @param outputPath requested HTML report path
   * @param sourcePath source roots used to resolve displayed files
   * @param verbose whether report generation should emit diagnostic details
   * @param forceOverwrite whether an existing non-append report may be replaced
   * @param finalSnapshot whether instrumentation has stopped and the snapshot is authoritative
   * @throws IOException when report data cannot be aggregated or written
   */
  public static void generateHtmlReport(
      String outputPath,
      String sourcePath,
      boolean verbose,
      boolean forceOverwrite,
      boolean finalSnapshot)
      throws IOException {
    synchronized (REPORT_LOCK) {
      Settings s = SETTINGS.get(); // one coherent configuration for the entire flush
      ReportPaths paths = ReportPaths.resolve(outputPath);
      Files.createDirectories(paths.outputDir);
      if (s.deltasOnly) {
        publishDeltasOnly(paths, sourcePath, verbose, finalSnapshot, s);
        return;
      }
      if (!s.append) {
        publishSnapshot(paths, sourcePath, verbose, forceOverwrite, finalSnapshot, s);
        return;
      }
      publishAppend(paths, sourcePath, verbose, forceOverwrite, finalSnapshot, s);
    }
  }

  /**
   * Append-mode publication under the inter-process lock. Try-with-resources guarantees the channel
   * closes even if lock acquisition or release throws.
   */
  private static void publishAppend(
      ReportPaths paths,
      String sourcePath,
      boolean verbose,
      boolean forceOverwrite,
      boolean finalSnapshot,
      Settings s)
      throws IOException {
    try (FileChannel lockChannel =
        FileChannel.open(paths.lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
      FileLock reportLock = acquireReportLock(lockChannel);
      if (reportLock == null) {
        // The OS releases the lock when its owner exits, so only a live but stalled writer
        // reaches here. Publishing the merged report needs the lock; recording this JVM's own
        // contribution does not, because each run writes its own file atomically under its own
        // name. The contribution is banked and publication is left to whichever writer next
        // takes the lock — the numbers survive the stall, only their publication waits.
        writeContribution(paths, collectData(sourcePath, verbose), finalSnapshot, s);
        LOGGER.log(
            Level.WARNING,
            "Report lock held for longer than {0}ms; recorded this run''s contribution and left"
                + " publication to the next writer that acquires it.",
            lockTimeoutMillis());
        return;
      }
      try {
        publishSnapshot(paths, sourcePath, verbose, forceOverwrite, finalSnapshot, s);
      } finally {
        reportLock.release();
      }
    }
  }

  /** Builds, writes, and publishes one snapshot; callers hold {@link #REPORT_LOCK}. */
  private static void publishSnapshot(
      ReportPaths paths,
      String sourcePath,
      boolean verbose,
      boolean forceOverwrite,
      boolean finalSnapshot,
      Settings s)
      throws IOException {
    List<FileData> data = collectData(sourcePath, verbose);
    long generatedAt = System.currentTimeMillis();
    String snapshotState = finalSnapshot ? STATE_FINAL : STATE_LIVE;
    MeasurementData measurements = measurementData(s);

    // The delta source is this JVM's own pre-aggregation contribution, kept counts-only: the
    // delta stream carries count increments, never file contents, so retaining contents here
    // would pin every source file in memory for the JVM's lifetime.
    Publication publication =
        PUBLICATIONS.computeIfAbsent(
            paths.htmlPath.toAbsolutePath().toString(), key -> new Publication());
    ReportAppendStore store = s.append ? new ReportAppendStore(measurements, s.projectGraph) : null;
    // Journalled but not yet sent to viewers.
    List<String> unsent = new ArrayList<>();
    if (store != null) {
      unsent.addAll(store.recover(paths));
      if (publication.deferred) {
        resumeFromCommitted(publication, paths);
      }
    }
    ReportPayload deltaSource =
        new ReportPayload(
            generatedAt,
            countsOnly(data),
            s.excludedPackages,
            measurements,
            snapshotState,
            null,
            null,
            s.projectGraph);
    DeltaPayload delta =
        ReportDeltaBuilder.buildDelta(publication.source, deltaSource, publication.sequence + 1L);

    // The snapshot advertises the exact sequence it contains so a viewer that receives that
    // delta skips it. A flush with nothing to say emits no delta and keeps the old watermark.
    long watermark = delta.hasChanges() ? delta.sequence : publication.sequence;
    ReportPayload localPayload =
        new ReportPayload(
            generatedAt,
            data,
            s.excludedPackages,
            measurements,
            snapshotState,
            Map.of(RUN_ID, watermark),
            null,
            s.projectGraph,
            null,
            ExecutionCountStore.getClassLoads());
    // A journalled delta is broadcast even if what follows fails: no later flush would resend it.
    // Broadcasting afterwards lets a viewer that has to resynchronise find the new snapshot.
    try {
      // Merging first means an incompatible contribution fails the flush before this run writes.
      ReportPayload fullPayload = localPayload;
      if (store != null) {
        fullPayload = store.mergeWithOtherRuns(paths, localPayload);
        store.stage(paths, localPayload);
      }

      // The journal record goes out before anything that advertises its sequence.
      String deltaJson = journalDelta(paths, delta, s.append, publication.source == null);
      publication.source = deltaSource;
      publication.sequence = watermark;
      if (deltaJson != null) {
        unsent.add(deltaJson);
      }

      if (store != null) {
        store.commit(paths);
      }
      renderAndWriteSnapshot(
          paths, fullPayload, publication, s.html, forceOverwrite || finalSnapshot);
    } finally {
      unsent.forEach(ReportGenerator::broadcast);
    }
  }

  /**
   * Deltas-only publication. The first flush of each JVM makes sure the output's base snapshot
   * exists, a zero-count inventory written by whichever JVM gets there first and shared only by
   * JVMs whose sources hash alike, then journals this JVM's {@code START}. Later flushes append a
   * {@code LIVE} delta when a count rose, and the shutdown flush always appends one {@code FINAL}.
   * The base plus every journalled delta is the whole measurement; a runId with a START but no
   * FINAL is a JVM that never shut down. The report lock is held only for the base check and the
   * appends.
   */
  private static void publishDeltasOnly(
      ReportPaths paths, String sourcePath, boolean verbose, boolean finalSnapshot, Settings s)
      throws IOException {
    Publication publication =
        PUBLICATIONS.computeIfAbsent(
            paths.htmlPath.toAbsolutePath().toString(), key -> new Publication());
    MeasurementData measurements = measurementData(s);
    ReportPayload current =
        new ReportPayload(
            System.currentTimeMillis(),
            countsOnly(collectData(sourcePath, verbose)),
            s.excludedPackages,
            measurements,
            STATE_LIVE,
            null,
            null,
            s.projectGraph);
    List<String> records = new ArrayList<>(2);
    if (!publication.started) {
      records.add(
          ReportJson.encodeDelta(
              new DeltaPayload(
                  2,
                  measurements.runId,
                  0L,
                  current.generatedAt,
                  false,
                  measurements,
                  List.of(),
                  STATE_START)));
    }
    DeltaPayload delta =
        ReportDeltaBuilder.buildDelta(
            publication.source,
            current,
            publication.sequence + 1L,
            finalSnapshot ? STATE_FINAL : STATE_LIVE);
    boolean journalDelta = finalSnapshot || delta.hasChanges();
    if (journalDelta) {
      records.add(ReportJson.encodeDelta(delta));
    }
    if (records.isEmpty()) {
      return;
    }
    try (FileChannel lockChannel =
        FileChannel.open(paths.lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
      FileLock reportLock = acquireReportLock(lockChannel);
      if (reportLock == null) {
        throw new IOException("Report lock held for longer than " + lockTimeoutMillis() + "ms");
      }
      try {
        if (!publication.started) {
          ensureBase(paths, current, s);
        }
        for (String record : records) {
          ReportOutput.appendRecord(paths.jsonlPath, record);
        }
      } finally {
        reportLock.release();
      }
    }
    publication.started = true;
    publication.source = current;
    if (journalDelta) {
      publication.sequence = delta.sequence;
    }
    records.forEach(ReportGenerator::broadcast);
  }

  /**
   * Writes the zero-count base snapshot unless another JVM has; then checks it measures alike and
   * was built from the same sources. A mismatch fails the flush and leaves the base as it is.
   */
  private static void ensureBase(ReportPaths paths, ReportPayload current, Settings s)
      throws IOException {
    String fingerprint = sourceFingerprint(current.files);
    if (Files.exists(paths.jsonPath)) {
      ReportPayload base = readSnapshot(paths.jsonPath);
      if (!new ReportAppendStore(current.measurements, s.projectGraph)
          .isCompatible(base.measurements)) {
        throw new IOException("Base snapshot was measured differently: " + paths.jsonPath);
      }
      if (!fingerprint.equals(base.sourceFingerprint)) {
        throw new IOException(
            "Source fingerprint mismatch for base "
                + paths.jsonPath
                + ": base "
                + base.sourceFingerprint
                + ", this JVM "
                + fingerprint);
      }
      return;
    }
    List<FileData> inventory = new ArrayList<>(current.files.size());
    for (FileData file : current.files) {
      FileData zero =
          new FileData(file.getPath(), Map.of(), null, file.getProject(), file.getChecksum());
      zero.setInstrumentedLines(file.getInstrumentedLines());
      zero.setInstrumentedLineNumbers(file.getInstrumentedLineNumbers());
      zero.setUnmeasuredLineNumbers(file.getUnmeasuredLineNumbers());
      zero.setUnmeasuredReason(file.getUnmeasuredReason());
      zero.setClassAccess(file.getClassAccess());
      zero.setCoveredLines(0);
      zero.setCoveragePct(0.0);
      inventory.add(zero);
    }
    atomicWrite(
        paths.jsonPath,
        ReportJson.encodeSnapshot(
            new ReportPayload(
                current.generatedAt,
                inventory,
                current.excludedPackages,
                current.measurements,
                STATE_BASE,
                null,
                null,
                current.projectGraph,
                fingerprint,
                null)));
  }

  /** SHA-256 over the sorted {@code project|path|checksum} of every file, as lowercase hex. */
  private static String sourceFingerprint(List<FileData> files) {
    MessageDigest digest;
    try {
      digest = MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is a required JDK algorithm", e);
    }
    files.stream()
        .map(file -> file.getProject() + "|" + file.getPath() + "|" + file.getChecksum())
        .sorted()
        .forEach(entry -> digest.update((entry + "\n").getBytes(StandardCharsets.UTF_8)));
    StringBuilder hex = new StringBuilder(64);
    for (byte b : digest.digest()) {
      hex.append(String.format("%02x", b));
    }
    return hex.toString();
  }

  /** Adopts what was journalled for this run while it was deferring, as the next delta's base. */
  private static void resumeFromCommitted(Publication publication, ReportPaths paths)
      throws IOException {
    Optional<ReportPayload> committed = ReportAppendStore.committed(paths, RUN_ID);
    if (committed.isPresent()) {
      ReportPayload own = committed.orElseThrow();
      publication.source =
          new ReportPayload(
              own.generatedAt,
              countsOnly(own.files),
              own.excludedPackages,
              own.measurements,
              own.snapshotState,
              null,
              null,
              own.projectGraph);
      publication.sequence = ReportAppendStore.watermark(own, RUN_ID);
    }
    publication.deferred = false;
  }

  private static void renderAndWriteSnapshot(
      ReportPaths paths,
      ReportPayload fullPayload,
      Publication publication,
      boolean htmlEnabled,
      boolean forceRender)
      throws IOException {
    // Re-render when the source set grows so newly loaded classes appear in the live viewer.
    // Count changes stay in the lightweight JSON/JSONP files; the final snapshot refreshes HTML.
    Set<String> currentFileKeys =
        fullPayload.files.stream()
            .map(file -> SourceIdentity.reportKey(file.getProject(), file.getPath()))
            .collect(Collectors.toSet());
    boolean rendered =
        htmlEnabled
            && (forceRender
                || publication.renderedFileKeys == null
                || !publication.renderedFileKeys.containsAll(currentFileKeys)
                || !Files.exists(paths.htmlPath));
    if (rendered) {
      renderReport(fullPayload, paths);
      publication.renderedFileKeys = currentFileKeys;
    }

    writeCountsArtifacts(paths, fullPayload, rendered);
  }

  /**
   * Writes the lightweight counts-only JSON and JSONP artifacts, derived solely from the payload.
   */
  private static void writeCountsArtifacts(
      ReportPaths paths, ReportPayload fullPayload, boolean rendered) throws IOException {
    ReportPayload countsPayload =
        new ReportPayload(
            fullPayload.generatedAt,
            countsOnly(fullPayload.files),
            fullPayload.excludedPackages,
            fullPayload.measurements,
            fullPayload.snapshotState,
            fullPayload.deltaWatermarks,
            fullPayload.unreconciled,
            fullPayload.projectGraph,
            null,
            fullPayload.classLoads);
    String countsJson = ReportJson.encodeSnapshot(countsPayload);
    atomicWrite(paths.jsonPath, countsJson);
    atomicWrite(
        paths.jsonpPath,
        "window.loadExecutionData && window.loadExecutionData(" + countsJson + ");");
    if (rendered) {
      ReportOutput.logSizes(paths);
    }
  }

  /** Copies file data without source contents, preserving counts and coverage metadata. */
  private static List<FileData> countsOnly(List<FileData> files) {
    List<FileData> stripped = new ArrayList<>(files.size());
    for (FileData fd : files) {
      FileData copy =
          new FileData(fd.getPath(), fd.getCounts(), null, fd.getProject(), fd.getChecksum());
      copy.setInstrumentedLines(fd.getInstrumentedLines());
      copy.setInstrumentedLineNumbers(fd.getInstrumentedLineNumbers());
      copy.setUnmeasuredLineNumbers(fd.getUnmeasuredLineNumbers());
      copy.setUnmeasuredReason(fd.getUnmeasuredReason());
      copy.setClassAccess(fd.getClassAccess());
      copy.setCoveredLines(fd.getCoveredLines());
      copy.setCoveragePct(fd.getCoveragePct());
      stripped.add(copy);
    }
    return stripped;
  }

  /**
   * Appends this flush's delta to the journal. Append mode uses this JVM's replaceable contribution
   * rather than the merged report, preventing duplicate cross-process emissions; a fresh non-append
   * run clears earlier deltas so prior sequence numbers are not replayed.
   *
   * @return the journalled record, or null when there was nothing to publish
   */
  private static String journalDelta(
      ReportPaths paths, DeltaPayload deltaPayload, boolean append, boolean firstFlush)
      throws IOException {
    if (!append && firstFlush) {
      Files.write(paths.jsonlPath, new byte[0]);
    }
    if (!deltaPayload.hasChanges()) {
      return null;
    }
    String deltaJson = ReportJson.encodeDelta(deltaPayload);
    ReportOutput.appendRecord(paths.jsonlPath, deltaJson);
    return deltaJson;
  }

  private static void broadcast(String deltaJson) {
    try {
      HotpathServer.broadcastEvent(deltaJson);
    } catch (RuntimeException | LinkageError e) {
      LOGGER.log(Level.FINE, "Could not broadcast live report delta", e);
    }
  }

  /**
   * Records this JVM's replaceable contribution without the report lock, for the next lock holder
   * to publish. It carries no watermark, since its counts are not journalled yet. Contents are kept
   * here: another process may render the merged HTML from this file.
   */
  private static void writeContribution(
      ReportPaths paths, List<FileData> data, boolean finalSnapshot, Settings s)
      throws IOException {
    Files.createDirectories(paths.runDirectory);
    ReportPayload contribution =
        new ReportPayload(
            System.currentTimeMillis(),
            data,
            s.excludedPackages,
            measurementData(s),
            finalSnapshot ? STATE_FINAL : STATE_LIVE,
            null,
            null,
            s.projectGraph,
            null,
            ExecutionCountStore.getClassLoads());
    atomicWrite(
        ReportAppendStore.deferredPath(paths, RUN_ID), ReportJson.encodeSnapshot(contribution));
    PUBLICATIONS.computeIfAbsent(
                paths.htmlPath.toAbsolutePath().toString(), key -> new Publication())
            .deferred =
        true;
  }

  /** Regenerates the report from a saved JSON data file. */
  public static void regenerateReport(String jsonPath, String outputPath) throws IOException {
    synchronized (REPORT_LOCK) {
      renderReport(readSnapshot(Path.of(jsonPath)), ReportPaths.resolve(outputPath));
    }
  }

  /**
   * Renders the HTML page of an append-mode report from its saved run contributions, which keep the
   * source the counts-only JSON drops. For a run made with {@code html=false}.
   *
   * @param outputPath the report's HTML path, whose sibling run directory holds the contributions
   * @throws IOException when no run is saved, the runs are incompatible, the report lock cannot be
   *     taken, or the page cannot be written
   */
  public static void renderFromRuns(String outputPath) throws IOException {
    synchronized (REPORT_LOCK) {
      ReportPaths paths = ReportPaths.resolve(outputPath);
      try (FileChannel lockChannel =
          FileChannel.open(paths.lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
        FileLock reportLock = acquireReportLock(lockChannel);
        if (reportLock == null) {
          throw new IOException("Report lock held for longer than " + lockTimeoutMillis() + "ms");
        }
        try {
          renderReport(ReportAppendStore.mergeSavedRuns(paths), paths);
        } finally {
          reportLock.release();
        }
      }
    }
  }

  /** Validates an existing append target; aggregation happens under the report lock at flush. */
  public static void rehydrate(String jsonPath, String sourcePath) {
    try {
      rehydrate(Path.of(jsonPath));
    } catch (RuntimeException e) {
      LOGGER.log(Level.WARNING, "Failed to validate existing append report: " + jsonPath, e);
    }
  }

  static void rehydrate(Path jsonPath) {
    try {
      if (!Files.exists(jsonPath)) {
        return;
      }
      ReportPayload payload = readSnapshot(jsonPath);
      Settings s = SETTINGS.get();
      if (!new ReportAppendStore(measurementData(s), s.projectGraph)
          .isCompatible(payload.measurements)) {
        LOGGER.warning("[APPEND] Existing report uses incompatible measurement settings; ignored");
      }
    } catch (Exception e) {
      LOGGER.log(Level.WARNING, "Failed to validate existing append report: " + jsonPath, e);
    }
  }

  static List<FileData> collectData(String sourcePath, boolean verbose) throws IOException {
    return ReportSourceCollector.collectData(sourcePath, verbose);
  }

  static void resetReportLocationLogForTests() {
    ReportOutput.resetReportLocationLogForTests();
  }

  /** Clears all per-path publication state so tests do not depend on execution order. */
  static void resetForTests() {
    synchronized (REPORT_LOCK) {
      PUBLICATIONS.clear();
      SETTINGS.set(Settings.defaults());
      ReportSourceCollector.resetForTests();
      ReportOutput.resetReportLocationLogForTests();
    }
  }

  private ReportGenerator() {}
}
