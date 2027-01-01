package io.github.sfkamath.jvmhotpath;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Builds the coverage denominator by reading {@code LineNumberTable} entries out of the classfiles
 * on the classpath, before (and independently of) any class loading.
 *
 * <p>This is what makes "how much of this library do we actually use" answerable. Recording the
 * denominator at instrumentation time only ever sees classes the JVM loaded, so a dependency class
 * that is never touched contributes nothing and disappears from the report — precisely the rows
 * worth looking at. Scanning artifacts up front registers every in-scope line whether or not it is
 * reached, so an unused class reports an honest 0%.
 *
 * <p>Classes generated at runtime never appear on the classpath; {@link ExecutionCountTransformer}
 * still registers those lazily when it instruments them.
 */
final class ClassFileInventoryScanner {

  private static final Logger LOGGER = Logger.getLogger(ClassFileInventoryScanner.class.getName());

  /**
   * Scans every classpath entry and seeds {@link ExecutionCountStore} with the instrumentable lines
   * of each in-scope class. Returns the number of classes registered.
   */
  static int scan(
      String classPath,
      Set<String> availableSources,
      List<String> includePackages,
      List<String> excludePackages,
      boolean verbose) {
    if (classPath == null || classPath.isBlank()) {
      return 0;
    }

    int classCount = 0;
    for (Path entry : ClassPathEntries.parse(classPath)) {
      Path path = entry.toAbsolutePath().normalize();
      if (!Files.exists(path)) {
        continue;
      }
      try {
        if (Files.isDirectory(path)) {
          classCount +=
              scanDirectory(
                  path,
                  path,
                  SourceIdentity.projectName(path),
                  availableSources,
                  includePackages,
                  excludePackages);
        } else if (ClassPathEntries.isArchive(path)) {
          classCount +=
              scanArchive(
                  path,
                  SourceIdentity.projectName(path),
                  availableSources,
                  includePackages,
                  excludePackages);
        }
      } catch (IOException | RuntimeException e) {
        // A broken or unreadable classpath entry must not stop the run; the denominator is simply
        // missing those classes and their files report no coverage rather than a wrong one.
        LOGGER.log(Level.FINE, "Could not scan classpath entry " + path + ": " + e.getMessage());
      }
    }

    if (verbose) {
      LOGGER.log(
          Level.INFO, "[INVENTORY] Registered instrumentable lines for {0} classes", classCount);
    }
    return classCount;
  }

  private static int scanDirectory(
      Path root,
      Path current,
      String project,
      Set<String> availableSources,
      List<String> includePackages,
      List<String> excludePackages)
      throws IOException {
    int count = 0;
    try (var stream = Files.list(current)) {
      for (Path p : stream.collect(Collectors.toList())) {
        if (Files.isDirectory(p)) {
          count +=
              scanDirectory(root, p, project, availableSources, includePackages, excludePackages);
        } else if (p.toString().endsWith(".class")) {
          String className =
              root.relativize(p).toString().replace('\\', '/').replaceAll("\\.class$", "");
          if (!InstrumentationFilter.inScope(
              className, availableSources, includePackages, excludePackages)) {
            continue;
          }
          try (InputStream in = Files.newInputStream(p)) {
            if (register(className, in)) {
              ExecutionCountStore.recordClassProject(className.replace('/', '.'), project);
              count++;
            }
          } catch (IOException | RuntimeException ignored) {
            // Unreadable or malformed classfile: skip it rather than fail the scan.
          }
        }
      }
    }
    return count;
  }

  private static int scanArchive(
      Path archive,
      String project,
      Set<String> availableSources,
      List<String> includePackages,
      List<String> excludePackages)
      throws IOException {
    int count = 0;
    try (ZipFile zip = new ZipFile(archive.toFile())) {
      Enumeration<? extends ZipEntry> entries = zip.entries();
      while (entries.hasMoreElements()) {
        ZipEntry entry = entries.nextElement();
        if (entry.isDirectory() || !entry.getName().endsWith(".class")) {
          continue;
        }
        String path = ClassPathEntries.entryPath(entry.getName());
        String className = path.substring(0, path.length() - ".class".length());
        if (!InstrumentationFilter.inScope(
            className, availableSources, includePackages, excludePackages)) {
          continue;
        }
        try (InputStream in = zip.getInputStream(entry)) {
          if (register(className, in)) {
            ExecutionCountStore.recordClassProject(className.replace('/', '.'), project);
            count++;
          }
        } catch (IOException | RuntimeException ignored) {
          // Skip malformed entries and keep scanning the rest of the archive.
        }
      }
    }
    return count;
  }

  /** Reads the class's line numbers and records them as the denominator. */
  private static boolean register(String className, InputStream in) throws IOException {
    Set<Integer> lines = new HashSet<>();
    // SKIP_FRAMES only: the code must be visited for LineNumberTable entries to surface, and
    // debug attributes must be kept for the same reason.
    ClassReader reader = new ClassReader(in);
    // Before the line check: an interface or annotation has no lines but still names its file icon.
    ExecutionCountStore.recordClassAccess(className.replace('/', '.'), reader.getAccess());
    reader.accept(new LineCollectingClassVisitor(lines), ClassReader.SKIP_FRAMES);
    if (lines.isEmpty()) {
      return false;
    }
    ExecutionCountStore.recordInstrumentedLines(className.replace('/', '.'), lines);
    return true;
  }

  /** Collects every line number in the class's {@code LineNumberTable}s. */
  private static final class LineCollectingClassVisitor extends ClassVisitor {

    private final Set<Integer> lines;

    LineCollectingClassVisitor(Set<Integer> lines) {
      super(Opcodes.ASM9);
      this.lines = lines;
    }

    @Override
    public MethodVisitor visitMethod(
        int access, String name, String descriptor, String signature, String[] exceptions) {
      return new MethodVisitor(Opcodes.ASM9) {
        @Override
        public void visitLineNumber(int line, Label start) {
          if (line > 0) {
            lines.add(line);
          }
        }
      };
    }
  }

  private ClassFileInventoryScanner() {}
}
