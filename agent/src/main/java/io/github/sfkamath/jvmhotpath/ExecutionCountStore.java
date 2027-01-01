package io.github.sfkamath.jvmhotpath;

import io.github.sfkamath.jvmhotpath.report.ClassLoads;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/** Thread-safe storage for execution counts. Each line in each class gets its own counter. */
public final class ExecutionCountStore {

  // Map: ClassName -> (LineNumber -> ExecutionCount)
  private static final Map<String, Map<Integer, LongAdder>> COUNTERS = new ConcurrentHashMap<>();
  // Map: ClassName -> SourceChecksum
  private static final Map<String, String> CHECKSUMS = new ConcurrentHashMap<>();
  /*
   * Map: ClassName -> Set of instrumentable line numbers (the denominator for line coverage).
   * Seeded up front by ClassFileInventoryScanner from the classfiles on the classpath, so classes
   * that never load still contribute a denominator and report an honest 0%. The transformer adds
   * to it lazily for runtime-generated classes that have no artifact to scan.
   */
  private static final Map<String, Set<Integer>> INSTRUMENTED_LINES = new ConcurrentHashMap<>();

  /**
   * Map: top-level ClassName -> project of the classpath entry it was inventoried from. A class
   * name alone cannot say which project's copy ran when two ship the same one; the classpath order
   * the scan follows is the order the application class loader resolves in, so the first entry is
   * the copy that ran.
   */
  private static final Map<String, String> CLASS_PROJECTS = new ConcurrentHashMap<>();

  /** Map: top-level ClassName -> its class-file access flags (interface, enum, record, ...). */
  private static final Map<String, Integer> CLASS_ACCESS = new ConcurrentHashMap<>();

  /** Classes that loaded without line counters, so their silence says nothing, and why. */
  private static final Map<String, String> UNCOUNTED_CLASSES = new ConcurrentHashMap<>();

  private static final LongAdder LOADED_CLASSES = new LongAdder();
  private static final LongAdder COUNTED_CLASSES = new LongAdder();

  /** Record the current checksum for a class. */
  public static void recordChecksum(String className, String checksum) {
    if (checksum != null) {
      CHECKSUMS.put(className, checksum);
    }
  }

  /** Get the current checksum for a class. */
  public static String getChecksum(String className) {
    return CHECKSUMS.get(className);
  }

  /**
   * Increment the execution count for a specific line in a class. Runs on every line hit, so a
   * known line takes no map lock, and threads sharing a line do not contend for one counter.
   */
  public static void recordExecution(String className, int lineNumber) {
    Map<Integer, LongAdder> classCounters = COUNTERS.get(className);
    LongAdder counter = classCounters == null ? null : classCounters.get(lineNumber);
    if (counter == null) {
      counter =
          COUNTERS
              .computeIfAbsent(className, k -> new ConcurrentHashMap<>())
              .computeIfAbsent(lineNumber, k -> new LongAdder());
    }
    counter.increment();
  }

  /** Get the execution count for a specific line. */
  public static long getCount(String className, int lineNumber) {
    Map<Integer, LongAdder> classCounters = COUNTERS.get(className);
    if (classCounters == null) {
      return 0;
    }
    LongAdder counter = classCounters.get(lineNumber);
    return counter == null ? 0 : counter.sum();
  }

  /**
   * Record the instrumentable lines of a class (the coverage denominator). Idempotent per (class,
   * line), so the up-front classfile scan and a later lazy registration for the same class merge
   * rather than conflict.
   */
  public static void recordInstrumentedLines(String className, Set<Integer> lines) {
    if (className == null || lines == null || lines.isEmpty()) {
      return;
    }
    Set<Integer> target =
        INSTRUMENTED_LINES.computeIfAbsent(className, k -> ConcurrentHashMap.newKeySet());
    for (Integer line : lines) {
      if (line != null && line > 0) {
        target.add(line);
      }
    }
  }

  /** Records the project a class was loaded from; the first recording for a class wins. */
  public static void recordClassProject(String className, String project) {
    if (className != null && project != null) {
      CLASS_PROJECTS.putIfAbsent(SourceIdentity.topLevelClassName(className), project);
    }
  }

  /** The project a class was loaded from, or null when its origin is unknown. */
  public static String getClassProject(String className) {
    return className == null
        ? null
        : CLASS_PROJECTS.get(SourceIdentity.topLevelClassName(className));
  }

  /** Records a class's access flags; nested classes are ignored, the file takes its top type's. */
  public static void recordClassAccess(String className, int access) {
    if (className != null && className.indexOf('$') < 0) {
      CLASS_ACCESS.put(className, access);
    }
  }

  /** Snapshot of every top-level class -> its access flags. */
  public static Map<String, Integer> getClassAccessSnapshot() {
    return Map.copyOf(CLASS_ACCESS);
  }

  /** Snapshot of every class -> its distinct instrumentable line numbers. */
  public static Map<String, Set<Integer>> getInstrumentedLinesSnapshot() {
    Map<String, Set<Integer>> snapshot = new HashMap<>();
    for (Map.Entry<String, Set<Integer>> entry : INSTRUMENTED_LINES.entrySet()) {
      snapshot.put(entry.getKey(), Set.copyOf(entry.getValue()));
    }
    return snapshot;
  }

  /** Records a class that loaded without line counters. */
  static void recordUncounted(String className, String reason) {
    UNCOUNTED_CLASSES.put(className, reason);
  }

  /** Snapshot of the classes that loaded without line counters, each with the reason. */
  static Map<String, String> getUncountedSnapshot() {
    return Map.copyOf(UNCOUNTED_CLASSES);
  }

  /** Records that an in-scope class loaded, with line counters or without. */
  static void recordLoad(boolean counted) {
    LOADED_CLASSES.increment();
    if (counted) {
      COUNTED_CLASSES.increment();
    }
  }

  /** In-scope classes loaded so far. Read in this order so that measured never exceeds loaded. */
  static ClassLoads getClassLoads() {
    long counted = COUNTED_CLASSES.sum();
    return new ClassLoads(LOADED_CLASSES.sum(), counted);
  }

  /** Get all execution counts. */
  public static Map<String, Map<Integer, Long>> getAllCountersSnapshot() {
    Map<String, Map<Integer, Long>> snapshot = new ConcurrentHashMap<>();
    for (Map.Entry<String, Map<Integer, LongAdder>> classEntry : COUNTERS.entrySet()) {
      Map<Integer, Long> lineCounts = new ConcurrentHashMap<>();
      for (Map.Entry<Integer, LongAdder> lineEntry : classEntry.getValue().entrySet()) {
        lineCounts.put(lineEntry.getKey(), lineEntry.getValue().sum());
      }
      snapshot.put(classEntry.getKey(), lineCounts);
    }
    return snapshot;
  }

  /** Clear all COUNTERS and CHECKSUMS. */
  public static void reset() {
    COUNTERS.clear();
    CHECKSUMS.clear();
    INSTRUMENTED_LINES.clear();
    CLASS_PROJECTS.clear();
    CLASS_ACCESS.clear();
    UNCOUNTED_CLASSES.clear();
    LOADED_CLASSES.reset();
    COUNTED_CLASSES.reset();
  }

  /**
   * Seeds the store with existing counts, but ONLY if the CHECKSUMS match.
   *
   * @param className The class to seed.
   * @param checksum The checksum from the saved report.
   * @param existingCounts The counts to add.
   * @return true if seeded, false if ignored due to checksum mismatch.
   */
  public static boolean seedCounts(
      String className, String checksum, Map<Integer, Long> existingCounts) {
    if (className == null || existingCounts == null || existingCounts.isEmpty()) {
      return false;
    }

    String currentChecksum = CHECKSUMS.get(className);
    // If we have a current checksum and it doesn't match the seed checksum, it's drift!
    if (currentChecksum != null && !currentChecksum.equals(checksum)) {
      return false;
    }

    Map<Integer, LongAdder> classCounters =
        COUNTERS.computeIfAbsent(className, k -> new ConcurrentHashMap<>());
    existingCounts.forEach(
        (line, count) -> classCounters.computeIfAbsent(line, k -> new LongAdder()).add(count));

    return true;
  }

  private ExecutionCountStore() {}
}
