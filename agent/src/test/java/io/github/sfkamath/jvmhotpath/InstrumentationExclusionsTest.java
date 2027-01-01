package io.github.sfkamath.jvmhotpath;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class InstrumentationExclusionsTest {

  @AfterEach
  void restoreBundledMarkers() {
    InstrumentationFilter.setGeneratedMarkers(InstrumentationExclusions.generatedMarkers(null));
  }

  private static boolean inScope(String className) {
    return InstrumentationFilter.inScope(className, Set.of(), List.of(), List.of());
  }

  @Test
  void bundledMarkersAreTheFrameworkGeneratedOnes() {
    List<String> markers = InstrumentationExclusions.generatedMarkers(null);
    assertTrue(markers.contains("$Definition"), markers.toString());
    assertTrue(markers.contains("$$SpringCGLIB$$"), markers.toString());
    assertEquals(6, markers.size());
  }

  @Test
  void aUserFileAddsMarkersAfterTheBundledOnes(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("exclusions.properties");
    Files.writeString(file, "generatedMarkers = $$MyProxy$$ , $Generated\n");

    List<String> markers = InstrumentationExclusions.generatedMarkers(file);

    assertEquals(8, markers.size());
    assertEquals(List.of("$$MyProxy$$", "$Generated"), markers.subList(6, 8));
  }

  @Test
  void anUnreadableUserFileLeavesTheBundledMarkers(@TempDir Path dir) {
    assertEquals(
        InstrumentationExclusions.generatedMarkers(null),
        InstrumentationExclusions.generatedMarkers(dir.resolve("missing.properties")));
  }

  @Test
  void theExclusionsOptionChangesWhatIsInstrumented(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("exclusions.properties");
    Files.writeString(file, "generatedMarkers=$$MyProxy$$\n");
    assertTrue(inScope("com/app/Service$$MyProxy$$"));

    new ExecutionCounterAgent().parseArguments("exclusions=" + file);

    assertFalse(inScope("com/app/Service$$MyProxy$$"));
    assertFalse(inScope("com/app/Service$$SpringCGLIB$$0"), "bundled markers still apply");
    assertTrue(inScope("com/app/Service"));
  }
}
