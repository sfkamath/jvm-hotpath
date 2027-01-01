package io.github.sfkamath.jvmhotpath;

import java.nio.file.Files;
import java.nio.file.Path;

/** Canonical mapping between binary class identity and the top-level Java source that owns it. */
final class SourceIdentity {

  /** Returns the top-level binary class owning a possibly nested binary class. */
  static String topLevelClassName(String className) {
    if (className == null) {
      return "";
    }
    int nested = className.indexOf('$');
    return nested < 0 ? className : className.substring(0, nested);
  }

  /** Returns the canonical Java source path for a binary class. */
  static String sourcePath(String className) {
    return topLevelClassName(className).replace('.', '/') + ".java";
  }

  /** Returns the project-qualified source key used by cumulative joins. */
  static String reportKey(String project, String path) {
    String normalizedProject = project == null || project.isBlank() ? "unknown" : project.trim();
    return normalizedProject + "::" + path;
  }

  /**
   * Names the project a source root or classpath entry belongs to.
   *
   * <p>Source roots and classpath entries go through the same rule so that a class's origin and its
   * source land on one name: {@code nitrite-5.3.0.jar} and {@code nitrite-5.3.0-sources.jar},
   * {@code app/target/classes} and {@code app/src/main/java}, {@code app/build/classes/java/main}
   * and {@code app/src/main/java}.
   */
  static String projectName(Path root) {
    if (root == null) {
      return "unknown";
    }
    if (Files.isRegularFile(root)) {
      Path fileName = root.getFileName();
      String name = fileName == null ? root.toString() : fileName.toString();
      if (ClassPathEntries.isArchive(root)) {
        name = name.substring(0, name.length() - 4);
      }
      if (name.endsWith("-sources")) {
        name = name.substring(0, name.length() - "-sources".length());
      }
      if (!name.isBlank()) {
        return name;
      }
    }
    String normalized = root.toString().replace('\\', '/');
    String[] segments = normalized.split("/", 0);
    for (int i = 0; i < segments.length; i++) {
      if ("src".equals(segments[i]) && i > 0) {
        return segments[i - 1];
      }
    }
    for (int i = 0; i < segments.length; i++) {
      if ("target".equals(segments[i]) && i > 0) {
        return segments[i - 1];
      }
    }
    // The last one: a Gradle output sits under the project's own build directory, whatever the
    // path above it is called.
    for (int i = segments.length - 1; i > 0; i--) {
      if ("build".equals(segments[i])) {
        return segments[i - 1];
      }
    }
    for (int i = segments.length - 1; i >= 0; i--) {
      if (!segments[i].isBlank()) {
        return segments[i];
      }
    }
    return "unknown";
  }

  private SourceIdentity() {}
}
