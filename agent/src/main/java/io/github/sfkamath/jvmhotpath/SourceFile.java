package io.github.sfkamath.jvmhotpath;

/** Resolved source content for one report entry, with the project it was found under. */
final class SourceFile {

  private final String content;
  private final String project;

  SourceFile(String content, String project) {
    this.content = content;
    this.project = project;
  }

  /** Placeholder content for a file the sourcepath could not resolve. */
  static SourceFile missing(String relativePath, String project) {
    return new SourceFile("// Source file not found: " + relativePath, project);
  }

  String content() {
    return content;
  }

  String project() {
    return project;
  }
}
