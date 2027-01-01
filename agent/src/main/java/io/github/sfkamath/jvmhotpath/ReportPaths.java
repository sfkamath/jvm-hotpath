package io.github.sfkamath.jvmhotpath;

import java.nio.file.Path;

/** Every file one report flush writes, derived once from the configured HTML output path. */
final class ReportPaths {

  final Path htmlPath;
  final Path outputDir;
  final Path jsonPath;
  final Path jsonpPath;
  final Path jsonlPath;

  /** Inter-process lock shared by cumulative and delta writers. */
  final Path lockPath;

  /** Replaceable per-run contributions folded into append-mode cumulative output. */
  final Path runDirectory;

  final String jsonFileName;
  final String jsonpFileName;
  final String jsonlFileName;

  static ReportPaths resolve(String outputPath) {
    String safeOutput =
        outputPath == null || outputPath.trim().isEmpty()
            ? "target/site/jvm-hotpath/execution-report.html"
            : outputPath;
    return new ReportPaths(Path.of(safeOutput));
  }

  ReportPaths(Path htmlPath) {
    this.htmlPath = htmlPath;
    Path parent = htmlPath.getParent();
    outputDir = parent == null ? Path.of(".") : parent;
    Path fileNamePath = htmlPath.getFileName();
    String fileName = fileNamePath == null ? "execution-report.html" : fileNamePath.toString();
    String stem =
        fileName.endsWith(".html") ? fileName.substring(0, fileName.length() - 5) : fileName;
    jsonFileName = stem + ".json";
    jsonpFileName = stem + ".js";
    jsonlFileName = stem + "-deltas.jsonl";
    jsonPath = outputDir.resolve(jsonFileName);
    jsonpPath = outputDir.resolve(jsonpFileName);
    jsonlPath = outputDir.resolve(jsonlFileName);
    lockPath = outputDir.resolve(stem + ".lock");
    runDirectory = outputDir.resolve(stem + "-runs");
  }
}
