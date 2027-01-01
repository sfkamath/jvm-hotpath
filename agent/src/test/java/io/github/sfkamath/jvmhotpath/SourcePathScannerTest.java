package io.github.sfkamath.jvmhotpath;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SourcePathScannerTest {

  @Test
  void trailingEmptySourcePathEntryIsIgnored(@TempDir Path sourceRoot) throws IOException {
    Files.writeString(sourceRoot.resolve("Probe.java"), "class Probe {}");

    Set<String> sources = SourcePathScanner.scan(sourceRoot + File.pathSeparator);

    assertEquals(Set.of("Probe.java"), sources);
  }
}
