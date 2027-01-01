package io.github.sfkamath.jvmhotpath;

import static io.github.sfkamath.jvmhotpath.ClassPathEntries.location;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.lifecycle.AppendProbe;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Separate JVMs appending to one report: together, in turn, killed half way and measured otherwise.
 */
class AppendRunsIT {
  private static final int CONCURRENT = 6;
  private static final int INTERRUPTED = 3;
  private static final int MAX_KILLS = 30;
  private static final long TIMEOUT_SECONDS = 60;
  private static final String PROBE = "com/example/lifecycle/AppendProbe.java";
  private static final String INCOMPATIBLE = "exclude=com.example.other,";
  private static final ObjectMapper MAPPER = new ObjectMapper();

  @TempDir Path dir;
  private final List<Process> processes = new ArrayList<>();
  private final Path sources = Path.of("src", "test", "java").toAbsolutePath();
  private String tickLine;

  @BeforeEach
  void findTickLine() throws IOException {
    List<String> lines = Files.readAllLines(sources.resolve(PROBE));
    tickLine = String.valueOf(lines.indexOf("    ticks++;") + 1);
  }

  @AfterEach
  void killLeftovers() {
    processes.forEach(Process::destroyForcibly);
  }

  @Test
  void concurrentAndSequentialRunsAddUpExactlyAndEverySnapshotIsWhole() throws Exception {
    List<Process> running = new ArrayList<>();
    for (int i = 0; i < CONCURRENT; i++) {
      running.add(launch(""));
    }
    long seen = 0;
    while (running.stream().anyMatch(Process::isAlive)) {
      if (Files.exists(dir.resolve("report.json"))) {
        long now = ticks(report());
        assertTrue(now >= seen, "the total never goes back: " + seen + " to " + now);
        seen = now;
      }
      Thread.sleep(5);
    }
    for (Process process : running) assertSucceeds(process);
    assertSucceeds(launch(""));
    assertSucceeds(launch(""));

    int runs = CONCURRENT + 2;
    assertEquals((long) runs * AppendProbe.TICKS, ticks(report()));
    assertEquals("FINAL", report().path("snapshotState").asText());
    Map<String, Long> journalled = journalledTicks();
    assertEquals(runs, journalled.size());
    journalled.forEach((run, ticks) -> assertEquals(AppendProbe.TICKS, ticks, run));
    assertNothingLeftAside();
  }

  /** What a killed run had journalled stays; what it had not is lost; neither is counted twice. */
  @Test
  void runsKilledWhilePublishingLeaveAReportThatStillAddsUp() throws Exception {
    assertSucceeds(launch(""));
    int interrupted = 0;
    for (int kills = 0; interrupted < INTERRUPTED; kills++) {
      assertTrue(kills < MAX_KILLS, "no kill landed inside a publication");
      Process victim = launch("");
      // One that has committed counts, so that the kill lands on a later publication.
      long before = ticks(report());
      while (victim.isAlive() && ticks(report()) == before) Thread.sleep(5);
      while (victim.isAlive() && unfinished().isEmpty()) Thread.onSpinWait();
      victim.destroyForcibly().waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS);
      if (!unfinished().isEmpty()) interrupted++;
      assertTrue(ticks(report()) >= before, "the last snapshot survives");
      for (Path leftover : unfinished()) {
        if (leftover.toString().endsWith(".tmp")) Files.delete(leftover);
      }
    }
    assertSucceeds(launch(""));

    long journalled = journalledTicks().values().stream().mapToLong(Long::longValue).sum();
    assertEquals(journalled, ticks(report()), "report and journal hold the same counts");
    assertTrue(journalled >= 2L * AppendProbe.TICKS, "both finished runs are whole");
    assertNothingLeftAside();
  }

  @Test
  void aRunMeasuredDifferentlyIsLeftOutWithoutStoppingTheOthers() throws Exception {
    assertSucceeds(launch(""));
    Process other = launch(INCOMPATIBLE);
    Process same = launch("");
    assertSucceeds(other);
    assertSucceeds(same);

    assertEquals(2L * AppendProbe.TICKS, ticks(report()));
    assertEquals(2, journalledTicks().size());
  }

  /** It cannot be told apart until somebody holds the lock again. */
  @Test
  void aRunMeasuredDifferentlyThatNeverGotTheLockDoesNotStopTheOthers() throws Exception {
    assertSucceeds(launch(""));
    Process holder =
        start(
            new ProcessBuilder(
                java(),
                "-cp",
                location(LockHolder.class).toString(),
                LockHolder.class.getName(),
                dir.resolve("report.lock").toString()));
    try (BufferedReader output =
        new BufferedReader(
            new InputStreamReader(holder.getInputStream(), StandardCharsets.UTF_8))) {
      assertEquals(LockHolder.LOCKED, output.readLine());
      Process other = launch(INCOMPATIBLE, "-Djvmhotpath.appendLockTimeoutMillis=50");
      assertSucceeds(other);
    }
    holder.getOutputStream().close();
    assertTrue(holder.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS));

    assertSucceeds(launch(""));
    assertEquals(2L * AppendProbe.TICKS, ticks(report()));
    assertTrue(logs().contains("used other measurement settings"), this::logs);
  }

  /** Files of a publication under way: temporary files and a staged contribution. */
  private List<Path> unfinished() throws IOException {
    List<Path> files = new ArrayList<>();
    for (Path directory : List.of(dir, dir.resolve("report-runs"))) {
      if (!Files.isDirectory(directory)) continue;
      try (Stream<Path> entries = Files.list(directory)) {
        entries
            .filter(
                path -> path.toString().endsWith(".tmp") || path.toString().endsWith(".pending"))
            .forEach(files::add);
      }
    }
    return files;
  }

  private void assertNothingLeftAside() throws IOException {
    try (Stream<Path> entries = Files.list(dir.resolve("report-runs"))) {
      List<String> names =
          entries
              .map(path -> String.valueOf(path.getFileName()))
              .filter(name -> !name.endsWith(".json"))
              .collect(Collectors.toList());
      assertEquals(List.of(), names);
    }
  }

  private JsonNode report() throws IOException {
    return MAPPER.readTree(dir.resolve("report.json").toFile());
  }

  /** What each run journalled, whose records must follow on from each other. */
  private Map<String, Long> journalledTicks() throws IOException {
    Map<String, Long> ticks = new TreeMap<>();
    Map<String, Long> sequences = new TreeMap<>();
    for (String line : Files.readAllLines(dir.resolve("report-deltas.jsonl"))) {
      JsonNode record = MAPPER.readTree(line);
      String run = record.path("runId").asText();
      assertEquals(sequences.merge(run, 1L, Long::sum), record.path("sequence").asLong(), line);
      assertFalse(record.path("reset").asBoolean(), line);
      ticks.merge(run, ticks(record), Long::sum);
    }
    sequences.forEach((run, sequence) -> {
      try {
        assertEquals(sequence, report().path("deltaWatermarks").path(run).asLong(), run);
      } catch (IOException e) {
        throw new AssertionError(e);
      }
    });
    return ticks;
  }

  private long ticks(JsonNode payload) {
    for (JsonNode file : payload.path("files")) {
      if (file.path("path").asText().equals(PROBE)) {
        return file.path("counts").path(tickLine).asLong();
      }
    }
    return 0;
  }

  private void assertSucceeds(Process process) throws Exception {
    assertTrue(process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS), this::logs);
    assertEquals(0, process.exitValue(), this::logs);
  }

  private Process launch(String options, String... vmArgs) throws IOException, URISyntaxException {
    List<String> command = new ArrayList<>(List.of(java()));
    command.addAll(List.of(vmArgs));
    command.addAll(
        List.of(
            "-javaagent:"
                + location(ExecutionCounterAgent.class)
                + "="
                + options
                + "append=true,flushInterval=1,output="
                + dir.resolve("report.html")
                + ",packages=com.example.lifecycle,sourcepath="
                + sources,
            "-cp",
            location(AppendProbe.class).toString(),
            AppendProbe.class.getName()));
    return start(
        new ProcessBuilder(command)
            .redirectErrorStream(true)
            .redirectOutput(dir.resolve("jvm-" + processes.size() + ".log").toFile()));
  }

  private Process start(ProcessBuilder builder) throws IOException {
    Process process = builder.start();
    processes.add(process);
    return process;
  }

  private static String java() {
    return Path.of(System.getProperty("java.home"), "bin", "java").toString();
  }

  private String logs() {
    StringBuilder logs = new StringBuilder();
    for (int i = 0; i < processes.size(); i++) {
      Path log = dir.resolve("jvm-" + i + ".log");
      try {
        if (Files.exists(log))
          logs.append(log.getFileName()).append('\n').append(Files.readString(log));
      } catch (IOException e) {
        logs.append(e.getMessage());
      }
    }
    return logs.toString();
  }
}
