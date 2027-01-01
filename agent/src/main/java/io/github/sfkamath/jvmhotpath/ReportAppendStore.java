package io.github.sfkamath.jvmhotpath;

import static io.github.sfkamath.jvmhotpath.ReportJson.readSnapshot;
import static io.github.sfkamath.jvmhotpath.ReportOutput.atomicWrite;

import io.github.sfkamath.jvmhotpath.report.ClassLoads;
import io.github.sfkamath.jvmhotpath.report.DeltaPayload;
import io.github.sfkamath.jvmhotpath.report.FileData;
import io.github.sfkamath.jvmhotpath.report.MeasurementData;
import io.github.sfkamath.jvmhotpath.report.ReportPayload;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Locks and merges compatible, replaceable per-JVM report contributions. */
final class ReportAppendStore {
  private static final Logger LOGGER = Logger.getLogger(ReportAppendStore.class.getName());
  private static final Comparator<ReportPayload> RUN_ORDER =
      Comparator.comparingLong((ReportPayload payload) -> payload.generatedAt)
          .thenComparing(
              payload -> payload.measurements == null ? null : payload.measurements.runId,
              Comparator.nullsFirst(Comparator.naturalOrder()));

  /** Contributions already warned about, which every flush meets again. */
  private static final Set<Path> LEFT_ASIDE = ConcurrentHashMap.newKeySet();

  private final MeasurementData measurements;
  private final ProjectGraph projectGraph;

  ReportAppendStore(MeasurementData measurements, ProjectGraph projectGraph) {
    this.measurements = measurements;
    this.projectGraph = projectGraph;
  }

  /** Bounded wait for the inter-process report lock, in milliseconds. */
  static long lockTimeoutMillis() {
    return Long.getLong("jvmhotpath.appendLockTimeoutMillis", 30_000L);
  }

  /**
   * Waits a bounded time for the inter-process report lock.
   *
   * <p>An unbounded wait lets one stalled writer stop every other process from ever publishing. The
   * wait is therefore capped; the caller banks its own contribution and returns rather than
   * blocking the application's shutdown indefinitely.
   *
   * @param channel open channel on the report lock file
   * @return the held lock, or null when the bounded wait elapsed first
   * @throws IOException when the lock file cannot be interrogated
   */
  static FileLock acquireReportLock(FileChannel channel) throws IOException {
    long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(lockTimeoutMillis());
    while (true) {
      FileLock attempt = channel.tryLock();
      if (attempt != null) {
        return attempt;
      }
      if (System.nanoTime() >= deadline) {
        return null;
      }
      try {
        Thread.sleep(25L);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        return null;
      }
    }
  }

  /**
   * Writes this run's next contribution aside. Called before its delta is journalled, so that once
   * the delta is published the counts behind it are already on disk.
   */
  void stage(ReportPaths paths, ReportPayload local) throws IOException {
    atomicWrite(pendingPath(paths, measurements.runId), ReportJson.encodeSnapshot(local));
  }

  /** Makes the staged contribution current, once its delta is journalled. */
  void commit(ReportPaths paths) throws IOException {
    promote(pendingPath(paths, measurements.runId), contributionPath(paths, measurements.runId));
  }

  /** Where a run's staged, not yet committed, contribution lives. */
  static Path pendingPath(ReportPaths paths, String runId) {
    return paths.runDirectory.resolve(runId + ".pending");
  }

  /**
   * Where a run puts its contribution when it cannot get the report lock. A separate file, so that
   * writing it touches nothing a lock holder may be recovering.
   */
  static Path deferredPath(ReportPaths paths, String runId) {
    return paths.runDirectory.resolve(runId + ".deferred");
  }

  static Path contributionPath(ReportPaths paths, String runId) {
    return paths.runDirectory.resolve(runId + ".json");
  }

  private static void promote(Path pending, Path contribution) throws IOException {
    Files.move(
        pending, contribution, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
  }

  /**
   * Brings every contribution left aside into effect, whether or not its writer is still running.
   * Callers hold the report lock, and run this before reading or staging any contribution.
   *
   * <p>A staged contribution becomes current if the delta it advertises reached the journal, and is
   * discarded if not. A deferred one holds counts nobody has journalled yet, so its delta is
   * published on its writer's behalf before it takes effect: a contribution's counts always match
   * the sequence it advertises.
   *
   * @return the journal records published for deferred contributions
   */
  List<String> recover(ReportPaths paths) throws IOException {
    Files.createDirectories(paths.runDirectory);
    importUnversionedReport(paths);
    for (Path pending : runFiles(paths, ".pending")) {
      recoverStaged(paths, pending);
    }
    List<String> published = new ArrayList<>();
    // A claim left by an interrupted recovery is older than a deferred file beside it.
    for (Path claimed : runFiles(paths, ".claimed")) {
      publishDeferred(paths, claimed).ifPresent(published::add);
    }
    for (Path deferred : runFiles(paths, ".deferred")) {
      // Claimed by renaming: its writer, which holds no lock, may replace it at any moment.
      Path claimed = withSuffix(deferred, ".claimed");
      promote(deferred, claimed);
      publishDeferred(paths, claimed).ifPresent(published::add);
    }
    return published;
  }

  /**
   * Preserves one pre-v2/pre-sidecar cumulative report as a baseline contribution. Once a run
   * directory has contributions every flush replaces its own runId file instead of adding the same
   * cumulative values again.
   */
  private void importUnversionedReport(ReportPaths paths) throws IOException {
    if (!runFiles(paths, ".json").isEmpty() || !Files.exists(paths.jsonPath)) {
      return;
    }
    ReportPayload legacy = readSnapshot(paths.jsonPath);
    if (!isCompatible(legacy.measurements)) {
      throw new IOException("Existing append report has incompatible measurement settings");
    }
    atomicWrite(paths.runDirectory.resolve("legacy.json"), ReportJson.encodeSnapshot(legacy));
  }

  private static void recoverStaged(ReportPaths paths, Path pending) throws IOException {
    ReportPayload staged = readSnapshot(pending);
    String runId = staged.measurements.runId;
    long sequence = watermark(staged, runId);
    if (sequence == 0L || isJournalled(paths.jsonlPath, runId, sequence)) {
      promote(pending, contributionPath(paths, runId));
    } else {
      Files.delete(pending);
    }
  }

  /**
   * Publishes a deferred contribution as its writer would have: stage, journal what it adds to the
   * committed counts, commit. Interrupted anywhere, running it again adds nothing twice.
   *
   * <p>A run is not checked against the others when it defers, as that takes the lock. One measured
   * differently is left where it is: failing here would stop every later run from publishing.
   */
  private Optional<String> publishDeferred(ReportPaths paths, Path claimed) throws IOException {
    ReportPayload deferred = readSnapshot(claimed);
    if (!isCompatible(deferred.measurements)) {
      if (LEFT_ASIDE.add(claimed)) {
        LOGGER.log(
            Level.WARNING,
            "[APPEND] {0} used other measurement settings and is not in this report",
            claimed.getFileName());
      }
      return Optional.empty();
    }
    String runId = deferred.measurements.runId;
    Optional<ReportPayload> committed = committed(paths, runId);
    long sequence = committed.map(payload -> watermark(payload, runId)).orElse(0L);
    DeltaPayload delta =
        ReportDeltaBuilder.buildDelta(committed.orElse(null), deferred, sequence + 1L);
    ReportPayload next =
        new ReportPayload(
            deferred.generatedAt,
            deferred.files,
            deferred.excludedPackages,
            deferred.measurements,
            deferred.snapshotState,
            Map.of(runId, delta.hasChanges() ? delta.sequence : sequence),
            null,
            deferred.projectGraph,
            null,
            deferred.classLoads);
    Path pending = pendingPath(paths, runId);
    atomicWrite(pending, ReportJson.encodeSnapshot(next));
    Optional<String> record = Optional.empty();
    if (delta.hasChanges()) {
      record = Optional.of(ReportJson.encodeDelta(delta));
      ReportOutput.appendRecord(paths.jsonlPath, record.orElseThrow());
    }
    promote(pending, contributionPath(paths, runId));
    Files.delete(claimed);
    return record;
  }

  /** A run's committed contribution, if it has one. */
  static Optional<ReportPayload> committed(ReportPaths paths, String runId) throws IOException {
    Path contribution = contributionPath(paths, runId);
    return Files.exists(contribution) ? Optional.of(readSnapshot(contribution)) : Optional.empty();
  }

  /** The last delta sequence of {@code runId} that a payload's counts include. */
  static long watermark(ReportPayload payload, String runId) {
    return payload.deltaWatermarks == null ? 0L : payload.deltaWatermarks.getOrDefault(runId, 0L);
  }

  private static Path withSuffix(Path file, String suffix) {
    String name = String.valueOf(file.getFileName());
    return file.resolveSibling(name.substring(0, name.lastIndexOf('.')) + suffix);
  }

  private static List<Path> runFiles(ReportPaths paths, String suffix) throws IOException {
    try (Stream<Path> stream = Files.list(paths.runDirectory)) {
      return stream
          .filter(path -> path.toString().endsWith(suffix))
          .sorted()
          .collect(Collectors.toList());
    }
  }

  private static boolean isJournalled(Path journal, String runId, long sequence)
      throws IOException {
    if (!Files.exists(journal)) {
      return false;
    }
    ReportOutput.discardTornRecord(journal);
    try (Stream<String> records = Files.lines(journal)) {
      return records.anyMatch(record -> isDelta(record, runId, sequence));
    }
  }

  private static boolean isDelta(String record, String runId, long sequence) {
    try {
      return ReportJson.matchesDelta(record, runId, sequence);
    } catch (IOException e) {
      LOGGER.log(Level.FINE, "Unreadable journal record", e);
      return false;
    }
  }

  /**
   * Folds every saved contribution into one payload, for a reader that is not itself a run.
   *
   * @throws IOException when no contribution is saved or two of them were measured differently
   */
  static ReportPayload mergeSavedRuns(ReportPaths paths) throws IOException {
    List<Path> saved = Files.isDirectory(paths.runDirectory) ? runFiles(paths, ".json") : List.of();
    if (saved.isEmpty()) {
      throw new IOException("No saved runs in " + paths.runDirectory);
    }
    List<ReportPayload> contributions = new ArrayList<>();
    for (Path contribution : saved) {
      contributions.add(readSnapshot(contribution));
    }
    ReportPayload latest =
        contributions.stream()
            .filter(payload -> payload.measurements != null)
            .max(RUN_ORDER)
            .orElse(contributions.get(0));
    ReportAppendStore store = new ReportAppendStore(latest.measurements, latest.projectGraph);
    for (int i = 0; i < contributions.size(); i++) {
      if (!store.isCompatible(contributions.get(i).measurements)) {
        throw new IOException("Incompatible append contribution: " + saved.get(i).getFileName());
      }
    }
    return store.mergePayloads(contributions);
  }

  /** Folds this JVM's contribution with every other run's, after {@link #recover}. */
  ReportPayload mergeWithOtherRuns(ReportPaths paths, ReportPayload local) throws IOException {
    List<Path> existingContributions = runFiles(paths, ".json");

    Path contributionPath = contributionPath(paths, measurements.runId);
    List<ReportPayload> contributions = new ArrayList<>();
    for (Path contribution : existingContributions) {
      ReportPayload payload = readSnapshot(contribution);
      if (!isCompatible(payload.measurements)) {
        throw new IOException("Incompatible append contribution: " + contribution.getFileName());
      }
      if (!contribution.equals(contributionPath)) {
        contributions.add(payload);
      }
    }
    contributions.add(local);
    return mergePayloads(contributions);
  }

  /**
   * Merges compatible per-run payloads into one cumulative snapshot.
   *
   * @param payloads contributions protected by the report lock
   * @return cumulative report payload
   * @throws IOException when the same logical source has drifted between contributions
   */
  private ReportPayload mergePayloads(List<ReportPayload> payloads) throws IOException {
    payloads.sort(RUN_ORDER);
    long generatedAt = 0L;
    Map<String, FileData> files = new HashMap<>();
    Map<String, Long> watermarks = new HashMap<>();
    List<String> unreconciled = new ArrayList<>();
    boolean allFinal = !payloads.isEmpty();
    ClassLoads loads = null;

    for (ReportPayload payload : payloads) {
      allFinal &= "FINAL".equals(payload.snapshotState);
      loads = payload.classLoads == null ? loads : payload.classLoads.plus(loads);
      if (payload.deltaWatermarks != null) {
        payload.deltaWatermarks.forEach(
            (run, sequence) -> watermarks.merge(run, sequence, Math::max));
      }
      if (payload.unreconciled != null) {
        payload.unreconciled.stream()
            .filter(note -> !unreconciled.contains(note))
            .forEach(unreconciled::add);
      }
      generatedAt = Math.max(generatedAt, payload.generatedAt);
      if (payload.files != null) {
        for (FileData incoming : payload.files) {
          mergeFile(files, incoming);
        }
      }
    }

    List<FileData> mergedFiles = new ArrayList<>(files.values());
    mergedFiles.sort(Comparator.comparing(FileData::getProject).thenComparing(FileData::getPath));
    return new ReportPayload(
        generatedAt,
        mergedFiles,
        measurements.excludePackages,
        measurements,
        unreconciled.isEmpty() ? (allFinal ? "FINAL" : "LIVE") : "UNRECONCILED",
        watermarks.isEmpty() ? null : watermarks,
        unreconciled.isEmpty() ? null : unreconciled,
        projectGraph,
        null,
        loads);
  }

  /**
   * Adds a source contribution, preserving project identity and recomputing coverage totals.
   *
   * @param files cumulative files keyed by project-qualified source path
   * @param incoming per-run source contribution
   * @throws IOException when checksums prove that the source changed between runs
   */
  private static void mergeFile(Map<String, FileData> files, FileData incoming) throws IOException {
    String key = SourceIdentity.reportKey(incoming.getProject(), incoming.getPath());
    FileData target = files.get(key);
    if (target == null) {
      target =
          new FileData(
              incoming.getPath(),
              incoming.getCounts(),
              incoming.getContent(),
              incoming.getProject(),
              incoming.getChecksum());
      files.put(key, target);
    } else {
      if (target.getChecksum() != null
          && incoming.getChecksum() != null
          && !target.getChecksum().equals(incoming.getChecksum())) {
        throw new IOException("Source drift while appending " + key);
      }
      Map<Integer, Long> counts = new HashMap<>(target.getCounts());
      incoming.getCounts().forEach((line, count) -> counts.merge(line, count, Long::sum));
      target.setCounts(counts);
      if (target.getContent() == null && incoming.getContent() != null) {
        target.setContent(incoming.getContent());
      }
    }
    if (target.getUnmeasuredReason() == null) {
      target.setUnmeasuredReason(incoming.getUnmeasuredReason());
    }
    Set<Integer> uncounted =
        union(target.getUnmeasuredLineNumbers(), incoming.getUnmeasuredLineNumbers());
    target.measure(
        union(target.getInstrumentedLineNumbers(), incoming.getInstrumentedLineNumbers()),
        uncounted);
  }

  private static Set<Integer> union(Set<Integer> first, Set<Integer> second) {
    Set<Integer> lines = new HashSet<>();
    if (first != null) lines.addAll(first);
    if (second != null) lines.addAll(second);
    return lines;
  }

  /** Returns whether a saved contribution was produced with compatible measurement semantics. */
  boolean isCompatible(MeasurementData previous) {
    if (previous == null) {
      return true;
    }
    return previous.schemaVersion == 2
        && previous.includePackages.equals(measurements.includePackages)
        && previous.excludePackages.equals(measurements.excludePackages)
        && Objects.equals(previous.inventoryFingerprint, measurements.inventoryFingerprint);
  }
}
