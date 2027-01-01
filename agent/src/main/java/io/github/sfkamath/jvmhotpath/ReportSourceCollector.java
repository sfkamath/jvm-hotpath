package io.github.sfkamath.jvmhotpath;

import io.github.sfkamath.jvmhotpath.report.FileData;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Joins source files, execution counts and coverage using project-qualified source identities. */
final class ReportSourceCollector {
  private static final Logger LOGGER = Logger.getLogger(ReportSourceCollector.class.getName());

  /**
   * Sources are read once per JVM: every flush used to walk and read every root again, which made
   * each flush cost the whole source tree. The contents stay in memory for the JVM's life; flushes
   * copy the entries and add the counts.
   */
  private static final Map<String, Map<String, FileData>> ROOT_SOURCES = new ConcurrentHashMap<>();

  /** Sources found for counted classes outside the root scan, including misses. */
  private static final Map<String, SourceFile> FOUND_SOURCES = new ConcurrentHashMap<>();

  static List<FileData> collectData(String sourcePath, boolean verbose) throws IOException {
    Map<String, Map<Integer, Long>> allCounters = ExecutionCountStore.getAllCountersSnapshot();
    List<SourceRoot> roots = parseSourceRoots(sourcePath);
    Map<String, FileData> fileDataMap = new HashMap<>();

    // 1. Initialize with all source files from roots (0 counts), read once per JVM
    rootSources(sourcePath, roots)
        .forEach((key, source) ->
            fileDataMap.put(
                key,
                new FileData(
                    source.getPath(),
                    new HashMap<>(),
                    source.getContent(),
                    source.getProject(),
                    source.getChecksum())));

    // Record checksums for current source state so rehydration can detect drift
    fileDataMap
        .values()
        .forEach(data -> {
          String className = data.getPath().replace('/', '.').replace(".java", "");
          ExecutionCountStore.recordChecksum(className, data.getChecksum());
        });

    // 2. Merge execution counts
    // className -> fileDataMap key, memoized so applyCoverage does not resolve (and re-read, and
    // re-scan archives for) the same source a second time.
    Map<String, String> resolvedKeys = new HashMap<>();

    if (!allCounters.isEmpty()) {
      Map<String, Map<Integer, Long>> groupedCounters = new HashMap<>();
      for (Map.Entry<String, Map<Integer, Long>> classEntry : allCounters.entrySet()) {
        String className = classEntry.getKey();
        String topLevelClass = SourceIdentity.topLevelClassName(className);

        Map<Integer, Long> targetMap =
            groupedCounters.computeIfAbsent(topLevelClass, k -> new HashMap<>());
        for (Map.Entry<Integer, Long> lineEntry : classEntry.getValue().entrySet()) {
          targetMap.merge(lineEntry.getKey(), lineEntry.getValue(), Long::sum);
        }
      }

      for (Map.Entry<String, Map<Integer, Long>> entry : groupedCounters.entrySet()) {
        String className = entry.getKey();
        Map<Integer, Long> counts = entry.getValue();
        String relativePath = SourceIdentity.sourcePath(className);

        // Try to find existing FileData or create new if not found in disk scan
        SourceFile sourceFile = findSourceContent(roots, className, relativePath);
        String project = sourceFile.project();
        String key = SourceIdentity.reportKey(project, relativePath);
        resolvedKeys.put(className, key);

        FileData data =
            fileDataMap.computeIfAbsent(
                key,
                k -> new FileData(relativePath, new HashMap<>(), sourceFile.content(), project));

        // Merge with any existing counts
        Map<Integer, Long> currentCounts = new HashMap<>(data.getCounts());
        counts.forEach((line, val) -> currentCounts.merge(line, val, Long::sum));
        data.setCounts(currentCounts);
      }
    }

    // Compute per-file line coverage (executed lines / instrumented lines) from the store's
    // instrumented-lines inventory. Inner classes are grouped to their top-level source file.
    applyCoverage(fileDataMap, roots, resolvedKeys);
    applyClassAccess(fileDataMap, roots, resolvedKeys);

    List<FileData> fileDataList = new ArrayList<>(fileDataMap.values());
    fileDataList.sort(Comparator.comparing(FileData::getPath));
    return fileDataList;
  }

  /** Every source file under the roots of {@code sourcePath}, read on first use only. */
  private static Map<String, FileData> rootSources(String sourcePath, List<SourceRoot> roots) {
    return ROOT_SOURCES.computeIfAbsent(
        String.valueOf(sourcePath),
        key -> {
          Map<String, FileData> sources = new HashMap<>();
          for (SourceRoot root : roots) {
            try {
              if (root.isArchive()) {
                collectArchiveSources(root, sources);
              } else {
                collectDirectorySources(root, sources);
              }
            } catch (IOException e) {
              LOGGER.log(Level.FINE, "Could not collect source root " + root.path(), e);
            }
          }
          // MicronautFlushIT asserts no flush after the first logs this.
          LOGGER.log(
              Level.FINE,
              "[SOURCES] Read {0} files from {1} roots",
              new Object[] {sources.size(), roots.size()});
          return Map.copyOf(sources);
        });
  }

  /** Forgets every read source, so a test can read changed files again. */
  static void resetForTests() {
    ROOT_SOURCES.clear();
    FOUND_SOURCES.clear();
  }

  /** Attaches each file's top-level class access flags, from which the report draws its icon. */
  private static void applyClassAccess(
      Map<String, FileData> fileDataMap, List<SourceRoot> roots, Map<String, String> resolvedKeys) {
    for (Map.Entry<String, Integer> entry :
        ExecutionCountStore.getClassAccessSnapshot().entrySet()) {
      String className = entry.getKey();
      String key = resolvedKeys.get(className);
      if (key == null) {
        String relativePath = SourceIdentity.sourcePath(className);
        key =
            SourceIdentity.reportKey(
                findSourceContent(roots, className, relativePath).project(), relativePath);
      }
      FileData data = fileDataMap.get(key);
      if (data != null) {
        data.setClassAccess(entry.getValue());
      }
    }
  }

  /**
   * Attaches the coverage fields (instrumentedLines, coveredLines, coveragePct) to each FileData.
   *
   * <p>The denominator is the store's instrumentable-line inventory, seeded from the classfiles on
   * the classpath rather than from what happened to load — so a dependency class nothing calls
   * reports 0% instead of vanishing. The numerator counts only executed lines that are themselves
   * in that inventory: counts rehydrated from a previous run can otherwise refer to lines outside
   * this run's inventory and push coverage past 100%. Lines of a class that loaded without counters
   * are in neither.
   *
   * <p>Inner classes ($Inner) are grouped to their top-level source file, mirroring how execution
   * counts are aggregated.
   */
  private static void applyCoverage(
      Map<String, FileData> fileDataMap, List<SourceRoot> roots, Map<String, String> resolvedKeys) {
    Map<String, Set<Integer>> instrumented = ExecutionCountStore.getInstrumentedLinesSnapshot();
    if (instrumented.isEmpty()) {
      return;
    }

    // Accumulate, per top-level class, the distinct instrumentable lines of it and its nested
    // classes — they all map to one source file.
    Map<String, Set<Integer>> perClass = new HashMap<>();
    Map<String, Set<Integer>> uncountedLines = new HashMap<>();
    Map<String, Set<String>> reasons = new HashMap<>();
    Map<String, String> uncounted = ExecutionCountStore.getUncountedSnapshot();
    for (Map.Entry<String, Set<Integer>> entry : instrumented.entrySet()) {
      String className = entry.getKey();
      String topLevelClass = SourceIdentity.topLevelClassName(className);
      perClass.computeIfAbsent(topLevelClass, k -> new HashSet<>()).addAll(entry.getValue());
      String reason = uncounted.get(className);
      if (reason != null) {
        reasons.computeIfAbsent(topLevelClass, k -> new TreeSet<>()).add(reason);
        uncountedLines
            .computeIfAbsent(topLevelClass, k -> new HashSet<>())
            .addAll(entry.getValue());
      }
    }

    for (Map.Entry<String, Set<Integer>> entry : perClass.entrySet()) {
      String className = entry.getKey();
      String relativePath = SourceIdentity.sourcePath(className);
      String key = resolvedKeys.get(className);
      if (key == null) {
        SourceFile sourceFile = findSourceContent(roots, className, relativePath);
        key = sourceFile.project() + "::" + relativePath;
      }
      FileData data = fileDataMap.get(key);
      if (data == null) {
        continue;
      }

      data.setUnmeasuredReason(String.join("; ", reasons.getOrDefault(className, Set.of())));
      data.measure(entry.getValue(), uncountedLines.get(className));
    }
  }

  /**
   * The source of a class, from the root of the project it was loaded from when that root has the
   * file, otherwise from the first root that does. Two projects may hold the same path; only the
   * class's origin says which copy its counts belong to.
   */
  private static SourceFile findSourceContent(
      List<SourceRoot> roots, String className, String relativePath) {
    String origin = ExecutionCountStore.getClassProject(className);
    StringBuilder lookup = new StringBuilder();
    roots.forEach(root -> lookup.append(root.path()).append(File.pathSeparatorChar));
    lookup.append('\n').append(relativePath).append('\n').append(origin);
    return FOUND_SOURCES.computeIfAbsent(
        lookup.toString(), key -> readSourceContent(roots, relativePath, origin));
  }

  private static SourceFile readSourceContent(
      List<SourceRoot> roots, String relativePath, String origin) {
    if (roots.isEmpty()) {
      return SourceFile.missing(relativePath, fallbackProject(roots));
    }

    // Two projects can hold the same path; read the copy the class was loaded from first.
    List<SourceRoot> ordered = new ArrayList<>(roots);
    ordered.sort(Comparator.comparing((SourceRoot root) -> !root.project().equals(origin)));
    for (SourceRoot root : ordered) {
      try {
        Optional<String> content =
            root.isArchive()
                ? findInArchive(root.path(), relativePath)
                : findInDirectory(root.path(), relativePath);
        if (content.isPresent()) {
          return new SourceFile(content.orElseThrow(), root.project());
        }
      } catch (IOException e) {
        LOGGER.log(Level.FINE, "Could not read source root " + root.path(), e);
      }
    }

    return SourceFile.missing(relativePath, fallbackProject(roots));
  }

  private static List<SourceRoot> parseSourceRoots(String sourcePath) {
    Map<Path, SourceRoot> deduplicated = new LinkedHashMap<>();
    for (Path entry : ClassPathEntries.parse(sourcePath)) {
      Path path = entry.toAbsolutePath().normalize();
      if (!Files.exists(path)) {
        continue;
      }

      if (Files.isDirectory(path)) {
        deduplicated.putIfAbsent(
            path, new SourceRoot(path, SourceIdentity.projectName(path), SourceRootType.DIRECTORY));
        continue;
      }

      if (Files.isRegularFile(path) && ClassPathEntries.isArchive(path)) {
        deduplicated.putIfAbsent(
            path, new SourceRoot(path, SourceIdentity.projectName(path), SourceRootType.ARCHIVE));
      }
    }
    return new ArrayList<>(deduplicated.values());
  }

  private static void collectDirectorySources(SourceRoot root, Map<String, FileData> fileDataMap)
      throws IOException {
    try (Stream<Path> walker = Files.walk(root.path())) {
      walker
          .filter(Files::isRegularFile)
          .filter(p -> p.toString().endsWith(".java"))
          .forEach(p -> {
            String relativePath = root.path().relativize(p).toString().replace('\\', '/');
            String content = "";
            try {
              content = Files.readString(p);
            } catch (IOException e) {
              LOGGER.log(Level.FINE, "Could not read source file " + p, e);
            }
            addSourceFile(fileDataMap, root, relativePath, content);
          });
    }
  }

  private static void collectArchiveSources(SourceRoot root, Map<String, FileData> fileDataMap)
      throws IOException {
    try (ZipFile zip = new ZipFile(root.path().toFile())) {
      Enumeration<? extends ZipEntry> entries = zip.entries();
      while (entries.hasMoreElements()) {
        ZipEntry entry = entries.nextElement();
        if (entry.isDirectory()) {
          continue;
        }
        String relativePath = ClassPathEntries.entryPath(entry.getName());
        if (!relativePath.endsWith(".java")) {
          continue;
        }
        addSourceFile(fileDataMap, root, relativePath, readArchiveEntry(zip, entry));
      }
    }
  }

  private static void addSourceFile(
      Map<String, FileData> fileDataMap, SourceRoot root, String relativePath, String content) {
    String checksum = calculateChecksum(content);
    fileDataMap.put(
        root.project() + "::" + relativePath,
        new FileData(relativePath, new HashMap<>(), content, root.project(), checksum));
  }

  static String calculateChecksum(String content) {
    if (content == null || content.isEmpty()) {
      return "0";
    }
    CRC32 crc = new CRC32();
    crc.update(content.getBytes(StandardCharsets.UTF_8));
    return Long.toHexString(crc.getValue());
  }

  private static Optional<String> findInDirectory(Path root, String relativePath)
      throws IOException {
    Path candidate = root.resolve(relativePath);
    if (Files.exists(candidate)) {
      return Optional.of(Files.readString(candidate));
    }

    Path relPath = Path.of(relativePath);
    try (Stream<Path> walker = Files.walk(root)) {
      Optional<Path> found =
          walker.filter(Files::isRegularFile).filter(p -> p.endsWith(relPath)).findFirst();
      if (found.isPresent()) {
        return Optional.of(Files.readString(found.orElseThrow()));
      }
    }

    return Optional.empty();
  }

  private static Optional<String> findInArchive(Path archive, String relativePath)
      throws IOException {
    try (ZipFile zip = new ZipFile(archive.toFile())) {
      ZipEntry exact = zip.getEntry(ClassPathEntries.entryPath(relativePath));
      if (exact != null && !exact.isDirectory()) {
        return Optional.of(readArchiveEntry(zip, exact));
      }

      Enumeration<? extends ZipEntry> entries = zip.entries();
      while (entries.hasMoreElements()) {
        ZipEntry entry = entries.nextElement();
        if (entry.isDirectory()) {
          continue;
        }
        String entryPath = ClassPathEntries.entryPath(entry.getName());
        if (entryPath.endsWith(relativePath)) {
          return Optional.of(readArchiveEntry(zip, entry));
        }
      }
    }

    return Optional.empty();
  }

  private static String readArchiveEntry(ZipFile zip, ZipEntry entry) throws IOException {
    try (InputStream in = zip.getInputStream(entry)) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  private static String fallbackProject(List<SourceRoot> roots) {
    if (!roots.isEmpty()) {
      return roots.get(0).project();
    }
    return "unknown";
  }

  private ReportSourceCollector() {}
}
