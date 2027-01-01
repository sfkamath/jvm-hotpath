package io.github.sfkamath.jvmhotpath;

import java.nio.file.Path;

/** One configured source root: a directory or a source archive, and the project it belongs to. */
final class SourceRoot {

  private final Path path;
  private final String project;
  private final SourceRootType type;

  SourceRoot(Path path, String project, SourceRootType type) {
    this.path = path;
    this.project = project;
    this.type = type;
  }

  Path path() {
    return path;
  }

  String project() {
    return project;
  }

  boolean isArchive() {
    return type == SourceRootType.ARCHIVE;
  }
}
