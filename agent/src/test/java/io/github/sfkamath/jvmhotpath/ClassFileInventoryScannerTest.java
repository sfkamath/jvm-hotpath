package io.github.sfkamath.jvmhotpath;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ClassFileInventoryScannerTest {

  @BeforeEach
  void setUp() {
    ExecutionCountStore.reset();
  }

  /**
   * The scanner must find lines for a class that was never loaded or instrumented — that is the
   * whole reason it exists. This test's own class is on the classpath and already loaded, so it
   * scans for a sibling test class it never touches.
   */
  @Test
  void testScansClassesFromTheClasspathWithoutLoadingThem() {
    int count =
        ClassFileInventoryScanner.scan(
            System.getProperty("java.class.path"),
            Set.of(),
            List.of("io/github/sfkamath/jvmhotpath/TransformerStrategyTest"),
            List.of(),
            false);

    assertTrue(count > 0, "Expected at least one class to be inventoried");
    Map<String, Set<Integer>> snapshot = ExecutionCountStore.getInstrumentedLinesSnapshot();
    Set<Integer> lines = snapshot.get("io.github.sfkamath.jvmhotpath.TransformerStrategyTest");
    assertNotNull(
        lines, "TransformerStrategyTest should be in the inventory: " + snapshot.keySet());
    assertFalse(lines.isEmpty(), "Inventory should carry real line numbers");
  }

  @Test
  void testExcludedPackagesAreNotInventoried() {
    ClassFileInventoryScanner.scan(
        System.getProperty("java.class.path"),
        Set.of(),
        List.of("io/github/sfkamath/jvmhotpath"),
        List.of("io/github/sfkamath/jvmhotpath/server"),
        false);

    Map<String, Set<Integer>> snapshot = ExecutionCountStore.getInstrumentedLinesSnapshot();
    assertTrue(
        snapshot.keySet().stream()
            .noneMatch(c -> c.startsWith("io.github.sfkamath.jvmhotpath.server")),
        "Excluded packages must stay out of the denominator: " + snapshot.keySet());
  }

  @Test
  void testScansClassesInsideAJar(@TempDir Path dir) throws Exception {
    // Dependencies arrive as jars, so archive scanning is the path that actually matters for the
    // library-reach use case.
    String entry = "io/github/sfkamath/jvmhotpath/TransformerStrategyTest.class";
    Path classes = ClassPathEntries.location(TransformerStrategyTest.class);
    Path jar = dir.resolve("lib.jar");
    ArchiveFixture.write(jar, Map.of(entry, Files.readAllBytes(classes.resolve(entry))));

    int count =
        ClassFileInventoryScanner.scan(jar.toString(), Set.of(), List.of(), List.of(), false);

    assertEquals(1, count);
    assertNotNull(
        ExecutionCountStore.getInstrumentedLinesSnapshot()
            .get("io.github.sfkamath.jvmhotpath.TransformerStrategyTest"));
  }

  /**
   * Two projects can ship the same class. The application class loader takes the first classpath
   * entry holding it, so that entry's project is the copy that ran, and the one the report joins
   * to.
   */
  @Test
  void theFirstClasspathEntryHoldingAClassNamesItsProject(@TempDir Path dir) throws Exception {
    String entry = "io/github/sfkamath/jvmhotpath/TransformerStrategyTest.class";
    Path classes = ClassPathEntries.location(TransformerStrategyTest.class);
    Map<String, byte[]> contents = Map.of(entry, Files.readAllBytes(classes.resolve(entry)));
    Path first = dir.resolve("first-copy-1.0.jar");
    Path second = dir.resolve("second-copy-1.0.jar");
    ArchiveFixture.write(first, contents);
    ArchiveFixture.write(second, contents);

    ClassFileInventoryScanner.scan(
        first + File.pathSeparator + second, Set.of(), List.of(), List.of(), false);

    assertEquals(
        "first-copy-1.0",
        ExecutionCountStore.getClassProject(
            "io.github.sfkamath.jvmhotpath.TransformerStrategyTest"));
    assertEquals(
        "first-copy-1.0",
        ExecutionCountStore.getClassProject(
            "io.github.sfkamath.jvmhotpath.TransformerStrategyTest$Nested"),
        "a nested class belongs to its top-level class's project");
  }

  /** A library's own manifest entries count too, in the JVM's order, and may name each other. */
  @Test
  void manifestEntriesFollowTheJarThatNamesThem(@TempDir Path dir) throws Exception {
    Path first = dir.resolve("first lib.jar");
    Path second = dir.resolve("second.jar");
    Path last = dir.resolve("last.jar");
    byte[] code = {0};
    ArchiveFixture.write(
        first,
        Map.of(
            "META-INF/MANIFEST.MF",
            "Manifest-Version: 1.0\nClass-Path: second.jar missing.jar http://example.invalid/a.jar\n"
                .getBytes(StandardCharsets.UTF_8),
            "A.class",
            code));
    ArchiveFixture.write(
        second,
        Map.of(
            "META-INF/MANIFEST.MF",
            "Manifest-Version: 1.0\nClass-Path: first%20lib.jar\n".getBytes(StandardCharsets.UTF_8),
            "B.class",
            code));
    ArchiveFixture.write(last, Map.of("C.class", code));

    assertEquals(
        String.join(File.pathSeparator, first.toString(), second.toString(), last.toString()),
        ClassPathEntries.withManifestEntries(first + File.pathSeparator + last));
  }

  /** A class's origin and its source have to land on one project name, or they never join. */
  @Test
  void classOutputsAndSourceRootsNameTheSameProject() {
    assertEquals("app", SourceIdentity.projectName(Path.of("/w/app/src/main/java")));
    assertEquals("app", SourceIdentity.projectName(Path.of("/w/app/target/classes")));
    assertEquals(
        "app", SourceIdentity.projectName(Path.of("/w/build/app/build/classes/java/main")));
  }

  @Test
  void testMissingAndBlankClasspathEntriesAreIgnored() {
    assertEquals(0, ClassFileInventoryScanner.scan(null, Set.of(), List.of(), List.of(), false));
    assertEquals(0, ClassFileInventoryScanner.scan("  ", Set.of(), List.of(), List.of(), false));
    assertEquals(
        0,
        ClassFileInventoryScanner.scan(
            "/does/not/exist" + File.pathSeparator + "  ", Set.of(), List.of(), List.of(), false));
  }
}
