package io.github.sfkamath.jvmhotpath;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Utility to scan source paths and identify available source files. */
final class SourcePathScanner {
  private static final Logger LOGGER = Logger.getLogger(SourcePathScanner.class.getName());

  /**
   * Scans the given source path and returns a set of available Java source files (e.g.,
   * "io/github/sfkamath/Foo.java").
   */
  static Set<String> scan(String sourcePath) {
    Set<String> availableSources = new HashSet<>();
    for (Path entry : ClassPathEntries.parse(sourcePath)) {
      Path path = entry.toAbsolutePath().normalize();
      if (!Files.exists(path)) {
        continue;
      }

      try {
        if (Files.isDirectory(path)) {
          scanDirectory(path, path, availableSources);
        } else if (ClassPathEntries.isArchive(path)) {
          scanArchive(path, availableSources);
        }
      } catch (IOException e) {
        LOGGER.log(Level.FINE, "Could not scan source path " + path, e);
      }
    }
    return availableSources;
  }

  private static void scanDirectory(Path root, Path current, Set<String> found) throws IOException {
    try (var stream = Files.list(current)) {
      stream.forEach(p -> {
        if (Files.isDirectory(p)) {
          try {
            scanDirectory(root, p, found);
          } catch (IOException e) {
            LOGGER.log(Level.FINE, "Could not scan source directory " + p, e);
          }
        } else if (p.toString().endsWith(".java")) {
          found.add(root.relativize(p).toString().replace('\\', '/'));
        }
      });
    }
  }

  private static void scanArchive(Path archive, Set<String> found) throws IOException {
    try (ZipFile zip = new ZipFile(archive.toFile())) {
      Enumeration<? extends ZipEntry> entries = zip.entries();
      while (entries.hasMoreElements()) {
        ZipEntry entry = entries.nextElement();
        if (!entry.isDirectory() && entry.getName().endsWith(".java")) {
          found.add(ClassPathEntries.entryPath(entry.getName()));
        }
      }
    }
  }

  private SourcePathScanner() {}
}
