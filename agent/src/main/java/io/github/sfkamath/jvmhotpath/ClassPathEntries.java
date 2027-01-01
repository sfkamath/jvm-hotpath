package io.github.sfkamath.jvmhotpath;

import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/** Path-list and archive-entry conventions shared by the classpath and sourcepath readers. */
final class ClassPathEntries {
  private static final Logger LOGGER = Logger.getLogger(ClassPathEntries.class.getName());
  private static final Pattern WHITESPACE = Pattern.compile("\\s+");
  private static final Pattern SEPARATOR = Pattern.compile(Pattern.quote(File.pathSeparator));

  private ClassPathEntries() {}

  static List<Path> parse(String paths) {
    List<Path> entries = new ArrayList<>();
    if (paths != null) {
      for (String element : SEPARATOR.split(paths)) {
        String entry = element.trim();
        if (!entry.isEmpty()) {
          entries.add(Path.of(entry));
        }
      }
    }
    return entries;
  }

  /**
   * The class path with each jar followed by the entries its manifest names, as the JVM searches
   * them. Launchers that shorten the command line, Surefire among them, pass one jar holding only
   * such a manifest. That jar is left out: it has no classes, and its name differs on every launch.
   */
  static String withManifestEntries(String paths) {
    Set<String> entries = new LinkedHashSet<>();
    for (Path entry : parse(paths)) {
      addWithManifestEntries(entry, entries, new HashSet<>());
    }
    return String.join(File.pathSeparator, entries);
  }

  private static void addWithManifestEntries(Path entry, Set<String> entries, Set<Path> visited) {
    if (!isArchive(entry) || !Files.isRegularFile(entry)) {
      entries.add(entry.toString());
      return;
    }
    if (!visited.add(entry.toAbsolutePath().normalize())) {
      return;
    }
    List<Path> named = new ArrayList<>();
    boolean launcherOnly = false;
    try (JarFile jar = new JarFile(entry.toFile())) {
      Manifest manifest = jar.getManifest();
      String value =
          manifest == null
              ? null
              : manifest.getMainAttributes().getValue(Attributes.Name.CLASS_PATH);
      if (value != null) {
        named = manifestPaths(entry, value);
        launcherOnly = jar.stream().noneMatch(file -> file.getName().endsWith(".class"));
      }
    } catch (IOException e) {
      LOGGER.log(Level.FINE, "Could not read the manifest of " + entry, e);
    }
    if (!launcherOnly) {
      entries.add(entry.toString());
    }
    for (Path path : named) {
      addWithManifestEntries(path, entries, visited);
    }
  }

  /** Manifest entries are space-separated URLs, relative to the jar; the JVM skips missing ones. */
  private static List<Path> manifestPaths(Path jar, String value) {
    List<Path> paths = new ArrayList<>();
    for (String url : WHITESPACE.split(value.trim())) {
      try {
        Path path = Path.of(jar.toUri().resolve(url));
        if (Files.exists(path)) {
          paths.add(path);
        }
      } catch (IllegalArgumentException | FileSystemNotFoundException e) {
        LOGGER.log(Level.FINE, "Not a file in the manifest of " + jar + ": " + url, e);
      }
    }
    return paths;
  }

  static boolean isArchive(Path path) {
    Path fileName = path.getFileName();
    if (fileName == null) {
      return false;
    }
    String name = fileName.toString().toLowerCase(Locale.ROOT);
    return name.endsWith(".jar") || name.endsWith(".zip");
  }

  static String entryPath(String name) {
    String normalized = name.replace('\\', '/');
    int start = 0;
    while (start < normalized.length() && normalized.charAt(start) == '/') {
      start++;
    }
    return normalized.substring(start);
  }

  static Path location(Class<?> type) throws URISyntaxException {
    return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI());
  }
}
