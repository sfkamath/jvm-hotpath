package io.github.sfkamath.jvmhotpath;

import static io.github.sfkamath.jvmhotpath.ClassPathEntries.location;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.lifecycle.LifecycleProbe;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Parallel JVMs sharing one {@code deltasOnly} output: one zero-count base, written once and shared
 * only by JVMs whose sources hash alike, and one journal holding each JVM's START, its deltas and
 * its FINAL, with nothing merged or rewritten between them.
 */
class DeltasOnlyIT {
  private static final int JVMS = 4;
  private static final long TIMEOUT_SECONDS = 60;
  private static final String PROBE = "com/example/lifecycle/LifecycleProbe.java";
  private static final ObjectMapper MAPPER = new ObjectMapper();

  @TempDir Path dir;
  private final List<Process> processes = new ArrayList<>();
  private final Path sources = Path.of("src", "test", "java").toAbsolutePath();

  @AfterEach
  void killLeftovers() {
    processes.forEach(Process::destroyForcibly);
  }

  @Test
  void parallelJvmsShareOneZeroBaseAndJournalTheirOwnLifecycle() throws Exception {
    runToCompletion(JVMS, sources);

    int tickLine = tickLine(sources.resolve(PROBE));
    JsonNode base = MAPPER.readTree(dir.resolve("report.json").toFile());
    assertEquals("BASE", base.path("snapshotState").asText(), "the base is the zero snapshot");
    assertFalse(base.path("sourceFingerprint").asText().isEmpty(), "the base names its sources");
    JsonNode probe = file(base.path("files"));
    assertTrue(
        lines(probe.path("instrumentedLineNumbers")).contains(tickLine),
        "the base carries the line inventory");
    assertTrue(probe.path("counts").isEmpty(), "every base count is zero");

    Map<String, List<JsonNode>> runs = runs();
    assertEquals(JVMS, runs.size(), "every JVM journals under its own runId");
    long ticks = 0;
    for (List<JsonNode> run : runs.values()) {
      assertComplete(run);
      for (JsonNode record : run) {
        assertFalse(record.path("reset").asBoolean(), "no counter went backwards");
        for (JsonNode file : record.path("files")) {
          if (file.path("path").asText().equals(PROBE)) {
            ticks += file.path("counts").path(String.valueOf(tickLine)).asLong();
          }
        }
      }
    }
    assertEquals((long) JVMS * LifecycleProbe.TICKS, ticks, "base plus deltas is the whole count");

    assertFalse(Files.exists(dir.resolve("report-runs")), "no per-JVM contributions");
    assertFalse(Files.exists(dir.resolve("report.html")), "no page");
    assertFalse(Files.exists(dir.resolve("report.js")), "no snapshot rewrites");
  }

  @Test
  void jvmWithDifferentSourcesFailsAgainstTheBaseAndLeavesItUntouched() throws Exception {
    runToCompletion(JVMS, sources);
    Path basePath = dir.resolve("report.json");
    byte[] base = Files.readAllBytes(basePath);
    byte[] journal = Files.readAllBytes(dir.resolve("report-deltas.jsonl"));

    Path changed = dir.resolve("changed-sources");
    copyTree(sources, changed);
    Files.writeString(changed.resolve(PROBE), "// changed\n", StandardOpenOption.APPEND);
    Process process = launch(JVMS, changed, false);
    assertTrue(process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS), () -> log(JVMS));

    String log = log(JVMS);
    assertTrue(log.contains("Source fingerprint mismatch"), log);
    assertTrue(log.contains(basePath.toString()), log);
    assertArrayEquals(base, Files.readAllBytes(basePath), "the base is never overwritten");
    assertArrayEquals(
        journal,
        Files.readAllBytes(dir.resolve("report-deltas.jsonl")),
        "a mismatched JVM journals nothing");
  }

  @Test
  void killedJvmLeavesStartWithoutFinal() throws Exception {
    Process held = launch(0, sources, true);
    waitForStart(held);
    String killedRun = runs().keySet().iterator().next();
    held.destroyForcibly().waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS);

    for (int i = 1; i <= 2; i++) {
      Process process = launch(i, sources, false);
      int jvm = i;
      assertTrue(process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS), () -> log(jvm));
      assertEquals(0, process.exitValue(), () -> log(jvm));
    }

    Map<String, List<JsonNode>> runs = runs();
    assertEquals(3, runs.size(), "every JVM that started is visible");
    List<JsonNode> killed = runs.remove(killedRun);
    assertEquals(1, killed.size(), "the killed JVM journalled only its START");
    assertEquals("START", killed.get(0).path("state").asText());
    runs.values().forEach(DeltasOnlyIT::assertComplete);
  }

  /** One START at sequence 0 with no files, then sequences 1, 2, ... ending in one FINAL. */
  private static void assertComplete(List<JsonNode> run) {
    JsonNode start = run.get(0);
    assertEquals("START", start.path("state").asText(), "a run opens with START");
    assertEquals(0, start.path("sequence").asLong(), "START is sequence 0");
    assertTrue(start.path("files").isEmpty(), "START carries no counts");
    for (int i = 1; i < run.size(); i++) {
      assertEquals(i, run.get(i).path("sequence").asLong(), "sequences follow on");
      String expected = i == run.size() - 1 ? "FINAL" : "LIVE";
      assertEquals(expected, run.get(i).path("state").asText(), "LIVE records, then one FINAL");
    }
    assertTrue(run.size() > 1, "a finished run journals a FINAL");
  }

  private void runToCompletion(int count, Path sourcePath) throws Exception {
    List<Process> launched = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      launched.add(launch(i, sourcePath, false));
    }
    for (int i = 0; i < count; i++) {
      Process process = launched.get(i);
      int jvm = i;
      assertTrue(process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS), () -> log(jvm));
      assertEquals(0, process.exitValue(), () -> log(jvm));
    }
  }

  private void waitForStart(Process process) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
    Path journal = dir.resolve("report-deltas.jsonl");
    while (!Files.exists(journal) || Files.readAllLines(journal).isEmpty()) {
      assertTrue(process.isAlive(), () -> log(0));
      assertTrue(System.nanoTime() < deadline, "no START record in time");
      Thread.sleep(50);
    }
  }

  /** Journal records grouped by runId, in journal order. */
  private Map<String, List<JsonNode>> runs() throws IOException {
    Map<String, List<JsonNode>> runs = new LinkedHashMap<>();
    for (String line : Files.readAllLines(dir.resolve("report-deltas.jsonl"))) {
      JsonNode record = MAPPER.readTree(line);
      runs.computeIfAbsent(record.path("runId").asText(), id -> new ArrayList<>()).add(record);
    }
    return runs;
  }

  private Process launch(int jvm, Path sourcePath, boolean hold)
      throws IOException, URISyntaxException {
    List<String> command =
        new ArrayList<>(
            List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-javaagent:"
                    + location(ExecutionCounterAgent.class)
                    + "=deltasOnly=true,flushInterval=0,output="
                    + dir.resolve("report.html")
                    + ",packages=com.example.lifecycle,sourcepath="
                    + sourcePath,
                "-cp",
                location(LifecycleProbe.class).toString(),
                LifecycleProbe.class.getName()));
    if (hold) {
      command.add(LifecycleProbe.HOLD);
    }
    Process process =
        new ProcessBuilder(command)
            .redirectErrorStream(true)
            .redirectOutput(dir.resolve("jvm-" + jvm + ".log").toFile())
            .start();
    processes.add(process);
    return process;
  }

  private static void copyTree(Path from, Path to) throws IOException {
    try (Stream<Path> walk = Files.walk(from)) {
      for (Path source : (Iterable<Path>) walk::iterator) {
        Path target = to.resolve(from.relativize(source).toString());
        if (Files.isDirectory(source)) {
          Files.createDirectories(target);
        } else {
          Files.copy(source, target);
        }
      }
    }
  }

  private static int tickLine(Path source) throws IOException {
    List<String> lines = Files.readAllLines(source);
    for (int i = 0; i < lines.size(); i++) {
      if (lines.get(i).contains("ticks++;")) {
        return i + 1;
      }
    }
    throw new IllegalStateException("no ticks++ line in " + source);
  }

  private static JsonNode file(JsonNode files) {
    for (JsonNode file : files) {
      if (file.path("path").asText().equals(PROBE)) {
        return file;
      }
    }
    throw new AssertionError("no " + PROBE + " in " + files);
  }

  private static Set<Integer> lines(JsonNode numbers) {
    Set<Integer> lines = new HashSet<>();
    numbers.forEach(number -> lines.add(number.asInt()));
    return lines;
  }

  private String log(int jvm) {
    try {
      return Files.readString(dir.resolve("jvm-" + jvm + ".log"));
    } catch (IOException e) {
      return "no log: " + e.getMessage();
    }
  }
}
