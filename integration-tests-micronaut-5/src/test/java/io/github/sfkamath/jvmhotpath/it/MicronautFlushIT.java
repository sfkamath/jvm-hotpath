package io.github.sfkamath.jvmhotpath.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.sfkamath.jvmhotpath.ReportGenerator;
import io.github.sfkamath.jvmhotpath.server.HotpathServer;
import io.micronaut.http.client.BlockingHttpClient;
import io.micronaut.http.client.HttpClient;
import io.micronaut.runtime.server.EmbeddedServer;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Drives the agent's flush in one JVM, lap by lap, and checks every published artifact: sources
 * read once, a counts-only snapshot per flush, and an append-only journal whose records are exactly
 * the increments between flushes.
 *
 * <p>Each test writes to its own directory, so its first flush has no previous publication and is
 * the baseline: its record holds every count recorded so far.
 */
@MicronautTest
class MicronautFlushIT {
  private static final String SAMPLE_DIR = "io/github/sfkamath/jvmhotpath/sample/micronaut/";
  private static final String ALPHA = SAMPLE_DIR + "AlphaController.java";
  private static final String BETA = SAMPLE_DIR + "BetaController.java";
  private static final ObjectMapper MAPPER = new ObjectMapper();

  /** How long the stream must stay quiet after a flush; broadcast happens within the flush. */
  private static final long STREAM_QUIET_MILLIS = 500;

  private static final String SOURCES_READ = "[SOURCES] Read";
  private static final String SOURCE_COLLECTOR =
      "io.github.sfkamath.jvmhotpath.ReportSourceCollector";

  /** Requests made between two flushes. */
  private record Lap(int alpha, int beta, int repeatCalls, int repeatTimes) {
    boolean idle() {
      return alpha == 0 && beta == 0 && repeatCalls == 0;
    }

    boolean touchesAlpha() {
      return alpha > 0 || repeatCalls > 0;
    }
  }

  /** Tuned so every path is hit alone, idle flushes sit between busy ones, and one hits all. */
  private static final List<Lap> LAPS =
      List.of(
          new Lap(5, 0, 0, 0),
          new Lap(0, 3, 0, 0),
          new Lap(0, 0, 0, 0),
          new Lap(0, 0, 2, 4),
          new Lap(1, 1, 1, 3),
          new Lap(0, 0, 0, 0),
          new Lap(0, 7, 0, 0));

  private static final Lap FINAL_LAP = new Lap(2, 0, 1, 2);

  @Inject EmbeddedServer embeddedServer;
  @TempDir Path dir;

  private String sourcePath;
  private Map<String, Integer> markers;

  @BeforeEach
  void requireAgent() throws IOException {
    assumeTrue(
        ManagementFactory.getRuntimeMXBean().getInputArguments().stream()
            .anyMatch(arg -> arg.startsWith("-javaagent:") && arg.contains("jvm-hotpath-agent")));
    Path sourceRoot = Path.of("src/main/java").toAbsolutePath().normalize();
    sourcePath = System.getProperty("jvmHotpathTestSourcepath", sourceRoot.toString());
    markers = new HashMap<>();
    readMarkers(sourceRoot.resolve(ALPHA));
    readMarkers(sourceRoot.resolve(BETA));
  }

  @Test
  void everyFlushJournalsExactlyItsLapAndTheLastIsFinal() throws Exception {
    Path html = dir.resolve("report.html");

    ReportGenerator.generateHtmlReport(html.toString(), sourcePath, false);
    Snapshot baseline = Snapshot.read(dir);
    List<JsonNode> records = journal(dir);
    assertTrue(records.size() <= 1, "the baseline flush writes at most one record");
    String runId = baseline.runId;
    long sequence = 0;
    if (!records.isEmpty()) {
      assertRecord(records.get(0), runId, 1);
      sequence = 1;
      assertEquals(
          baseline.counts, increments(records.get(0)), "the baseline record is every count so far");
    }
    assertSnapshot(baseline, runId, "LIVE", sequence, records);
    String page = Files.readString(html);

    Snapshot before = baseline;
    for (int i = 0; i < LAPS.size(); i++) {
      Lap lap = LAPS.get(i);
      String label = "lap " + (i + 1) + " " + lap;
      run(lap);
      ReportGenerator.generateHtmlReport(html.toString(), sourcePath, false);
      Snapshot after = Snapshot.read(dir);
      sequence = assertLap(label, lap, before, after, runId, sequence, "LIVE");
      assertEquals(page, Files.readString(html), label + ": a live flush must not re-render");
      before = after;
    }

    run(FINAL_LAP);
    ReportGenerator.generateHtmlReport(html.toString(), sourcePath, false, true, true);
    Snapshot last = Snapshot.read(dir);
    assertLap("final lap " + FINAL_LAP, FINAL_LAP, before, last, runId, sequence, "FINAL");
    assertNotEquals(page, Files.readString(html), "the final flush renders the page");
  }

  @Test
  void streamDeliversEachLapAsTheJournalledRecord() throws Exception {
    Path html = dir.resolve("report.html");
    int port;
    // A chosen port: port 0 makes the server write .hotpath-port into the working directory.
    try (ServerSocket free = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      port = free.getLocalPort();
    }
    HotpathServer.start(port);
    assertEquals(port, HotpathServer.getPort(), "the live server is up");
    BlockingQueue<String> events = new LinkedBlockingQueue<>();
    CountDownLatch subscribed = new CountDownLatch(1);
    java.net.http.HttpClient http = java.net.http.HttpClient.newHttpClient();
    try {
      http.sendAsync(
              HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/stream")).build(),
              HttpResponse.BodyHandlers.ofLines())
          .thenAccept(response ->
              response
                  .body()
                  .forEach(line -> {
                    if (line.startsWith(": subscribed")) {
                      subscribed.countDown();
                    } else if (line.startsWith("data: ")) {
                      events.add(line.substring("data: ".length()));
                    }
                  }));
      assertTrue(subscribed.await(10, TimeUnit.SECONDS), "subscribed to /stream");

      ReportGenerator.generateHtmlReport(html.toString(), sourcePath, false);
      Snapshot before = Snapshot.read(dir);
      long sequence = journal(dir).size();
      assertStreamed("baseline", sequence == 1, events);
      for (int i = 0; i < LAPS.size(); i++) {
        Lap lap = LAPS.get(i);
        String label = "stream lap " + (i + 1) + " " + lap;
        run(lap);
        ReportGenerator.generateHtmlReport(html.toString(), sourcePath, false);
        Snapshot after = Snapshot.read(dir);
        sequence = assertLap(label, lap, before, after, before.runId, sequence, "LIVE");
        assertStreamed(label, !lap.idle(), events);
        before = after;
      }
      run(FINAL_LAP);
      ReportGenerator.generateHtmlReport(html.toString(), sourcePath, false, true, true);
      assertLap(
          "stream final", FINAL_LAP, before, Snapshot.read(dir), before.runId, sequence, "FINAL");
      assertStreamed("stream final", true, events);
    } finally {
      HotpathServer.stop();
      http.close();
    }
  }

  /**
   * A busy flush streams exactly its journal record, byte for byte; an idle one streams nothing.
   */
  private void assertStreamed(String label, boolean busy, BlockingQueue<String> events)
      throws Exception {
    if (busy) {
      String event = events.poll(10, TimeUnit.SECONDS);
      List<String> lines = Files.readAllLines(dir.resolve("report-deltas.jsonl"));
      assertEquals(lines.get(lines.size() - 1), event, label + ": the event is the journal record");
    }
    assertEquals(
        null,
        events.poll(STREAM_QUIET_MILLIS, TimeUnit.MILLISECONDS),
        label + ": no further event");
  }

  @Test
  void sourcesAreReadOnceEver() throws Exception {
    Path html = dir.resolve("report.html");
    Logger collector = Logger.getLogger(SOURCE_COLLECTOR);
    Level level = collector.getLevel();
    collector.setLevel(Level.FINE);
    List<String> reads;
    try (CapturedJulLogs logs = CapturedJulLogs.of(SOURCE_COLLECTOR)) {
      ReportGenerator.generateHtmlReport(html.toString(), sourcePath, false);
      for (Lap lap : LAPS) {
        run(lap);
        ReportGenerator.generateHtmlReport(html.toString(), sourcePath, false);
      }
      run(FINAL_LAP);
      ReportGenerator.generateHtmlReport(html.toString(), sourcePath, false, true, true);
      reads =
          logs.records().stream()
              .filter(r -> r.getMessage() != null && r.getMessage().startsWith(SOURCES_READ))
              .map(r -> MessageFormat.format(r.getMessage(), r.getParameters()))
              .toList();
    } finally {
      collector.setLevel(level);
    }

    // The agent read every source at startup; no flush after that may read them again.
    assertEquals(
        List.of(),
        reads,
        (LAPS.size() + 2) + " flushes after startup must not re-read the sources");
  }

  @Test
  void htmlFalseWritesEveryDataFileButNeverThePage() throws Exception {
    Path html = dir.resolve("report.html");
    ReportGenerator.setHtmlReport(false);
    try {
      ReportGenerator.generateHtmlReport(html.toString(), sourcePath, false);
      Snapshot baseline = Snapshot.read(dir);
      long sequence = journal(dir).size();
      run(LAPS.get(0));
      ReportGenerator.generateHtmlReport(html.toString(), sourcePath, false);
      Snapshot live = Snapshot.read(dir);
      sequence =
          assertLap("html=false lap", LAPS.get(0), baseline, live, live.runId, sequence, "LIVE");
      run(FINAL_LAP);
      ReportGenerator.generateHtmlReport(html.toString(), sourcePath, false, true, true);
      assertLap(
          "html=false final", FINAL_LAP, live, Snapshot.read(dir), live.runId, sequence, "FINAL");
    } finally {
      ReportGenerator.setHtmlReport(true);
    }

    assertFalse(Files.exists(html), "html=false must never write the page, not even when final");
    assertTrue(Files.exists(dir.resolve("report.js")), "the JSONP is still written");
  }

  @Test
  void appendModeKeepsOneContributionAndRendersThePageFromRuns() throws Exception {
    Path html = dir.resolve("report.html");
    // Later tests in this JVM read the agent's settings, so only append is switched and restored.
    boolean agentAppend = Boolean.parseBoolean(agentOptions().getOrDefault("append", "false"));
    ReportGenerator.setAppend(true);
    ReportGenerator.setHtmlReport(false);
    try {
      ReportGenerator.generateHtmlReport(html.toString(), sourcePath, false);
      Snapshot before = Snapshot.read(dir);
      long sequence = journal(dir).size();
      assertSnapshot(before, before.runId, "LIVE", sequence, journal(dir));
      assertContribution(before, "LIVE");
      for (int i = 0; i < LAPS.size(); i++) {
        Lap lap = LAPS.get(i);
        run(lap);
        ReportGenerator.generateHtmlReport(html.toString(), sourcePath, false);
        Snapshot after = Snapshot.read(dir);
        sequence =
            assertLap(
                "append lap " + (i + 1) + " " + lap,
                lap,
                before,
                after,
                before.runId,
                sequence,
                "LIVE");
        assertContribution(after, "LIVE");
        before = after;
      }
      run(FINAL_LAP);
      ReportGenerator.generateHtmlReport(html.toString(), sourcePath, false, true, true);
      Snapshot last = Snapshot.read(dir);
      assertLap(
          "append final " + FINAL_LAP, FINAL_LAP, before, last, before.runId, sequence, "FINAL");
      assertContribution(last, "FINAL");
    } finally {
      ReportGenerator.setHtmlReport(true);
      ReportGenerator.setAppend(agentAppend);
    }
    assertFalse(Files.exists(html), "html=false leaves no page in append mode either");

    ReportGenerator.renderFromRuns(html.toString());

    JsonNode embedded = MAPPER.readTree(embeddedPayload(html));
    assertEquals(
        Snapshot.read(dir).counts,
        nonZeroCounts(embedded.path("files")),
        "the page rendered from runs shows the final counts");
    assertTrue(carriesSource(embedded, ALPHA), "the page rendered from runs carries the source");
  }

  /**
   * In append mode the one JVM leaves exactly one committed contribution, agreeing with the
   * snapshot.
   */
  private void assertContribution(Snapshot snapshot, String state) throws IOException {
    Path runs = dir.resolve("report-runs");
    List<String> names;
    try (var files = Files.list(runs)) {
      names = files.map(file -> file.getFileName().toString()).sorted().toList();
    }
    assertEquals(
        List.of(snapshot.runId + ".json"), names, "one committed contribution, nothing staged");
    JsonNode contribution =
        MAPPER.readTree(Files.readString(runs.resolve(snapshot.runId + ".json")));
    assertEquals(
        state, contribution.path("snapshotState").asString(), "contribution snapshotState");
    assertEquals(
        snapshot.watermark,
        contribution.path("deltaWatermarks").path(snapshot.runId).asLong(),
        "the contribution advertises the snapshot's sequence");
    assertEquals(snapshot.counts, nonZeroCounts(contribution.path("files")), "contribution counts");
    assertTrue(carriesSource(contribution, ALPHA), "the contribution keeps the source");
  }

  private static boolean carriesSource(JsonNode payload, String path) {
    for (JsonNode file : payload.path("files").values()) {
      if (file.path("path").asString().endsWith(path)) {
        JsonNode content = file.path("content");
        return !content.isMissingNode() && !content.isNull() && !content.asString().isEmpty();
      }
    }
    return false;
  }

  /** The gzipped, base64 payload the page inlines for its first render. */
  private static String embeddedPayload(Path html) throws IOException {
    Matcher m =
        Pattern.compile("window\\.REPORT_DATA = \"([^\"]+)\"").matcher(Files.readString(html));
    assertTrue(m.find(), "no embedded payload in " + html);
    try (GZIPInputStream in =
        new GZIPInputStream(new ByteArrayInputStream(Base64.getDecoder().decode(m.group(1))))) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  /** The options this JVM's agent was started with, split the way the agent splits them. */
  private static Map<String, String> agentOptions() {
    String arg =
        ManagementFactory.getRuntimeMXBean().getInputArguments().stream()
            .filter(a -> a.startsWith("-javaagent:") && a.contains("jvm-hotpath-agent"))
            .findFirst()
            .orElseThrow();
    Map<String, String> options = new HashMap<>();
    int start = arg.indexOf('=');
    String current = null;
    for (String token : arg.substring(start + 1).split(",", 0)) {
      if (token.contains("=")) {
        current = token.substring(0, token.indexOf('='));
        options.put(current, token.substring(token.indexOf('=') + 1));
      } else if (current != null) {
        options.put(current, options.get(current) + "," + token);
      }
    }
    return options;
  }

  /** Checks one lap's record and snapshot against the requests made; returns the new sequence. */
  private long assertLap(
      String label,
      Lap lap,
      Snapshot before,
      Snapshot after,
      String runId,
      long sequence,
      String state)
      throws IOException {
    List<JsonNode> records = journal(dir);
    Map<String, Map<Integer, Long>> grown = difference(before.counts, after.counts);
    long next = sequence;
    if (lap.idle()) {
      assertEquals(sequence, records.size(), label + ": an idle flush journals nothing");
      assertEquals(Map.of(), grown, label + ": an idle flush changes no count");
    } else {
      next = sequence + 1;
      assertEquals(next, records.size(), label + ": a busy flush journals exactly one record");
      JsonNode record = records.get(records.size() - 1);
      assertRecord(record, runId, next);
      Map<String, Map<Integer, Long>> increments = increments(record);
      assertEquals(grown, increments, label + ": the record is exactly what the snapshot grew by");
      assertEquals(
          lap.touchesAlpha(),
          hasFile(increments, ALPHA),
          label + ": AlphaController appears only in laps that call it");
      assertEquals(
          lap.beta > 0,
          hasFile(increments, BETA),
          label + ": BetaController appears only when called");
    }
    assertEquals(lap.alpha, count(grown, ALPHA, "alpha-index"), label + ": /alpha");
    assertEquals(
        (long) lap.repeatCalls * lap.repeatTimes,
        count(grown, ALPHA, "alpha-repeat"),
        label + ": /alpha/repeat");
    assertEquals(lap.beta, count(grown, BETA, "beta-index"), label + ": /beta");
    assertSnapshot(after, runId, state, next, records);
    return next;
  }

  private void assertSnapshot(
      Snapshot snapshot, String runId, String state, long sequence, List<JsonNode> records) {
    assertEquals(runId, snapshot.runId, "one JVM keeps one runId");
    assertEquals(state, snapshot.state, "snapshotState");
    assertEquals(
        sequence, snapshot.watermark, "the snapshot advertises the last journalled sequence");
    assertFalse(snapshot.carriesSource, "the snapshot is counts-only");
    Map<String, Map<Integer, Long>> summed = new HashMap<>();
    records.forEach(record ->
        increments(record)
            .forEach((file, lines) ->
                lines.forEach((line, hits) ->
                    summed
                        .computeIfAbsent(file, k -> new HashMap<>())
                        .merge(line, hits, Long::sum))));
    assertEquals(snapshot.counts, summed, "summed records equal the snapshot, line for line");
    Integer never = markers.get("beta-never");
    assertTrue(
        snapshot.inventory(BETA).contains(never),
        "an uncalled line stays in the inventory: " + snapshot.inventory(BETA));
    assertEquals(0L, count(snapshot.counts, BETA, "beta-never"), "an uncalled line has no count");
  }

  private static void assertRecord(JsonNode record, String runId, long sequence) {
    assertEquals(2, record.path("schemaVersion").asInt(), "record schemaVersion");
    assertEquals(runId, record.path("runId").asString(), "record runId");
    assertEquals(sequence, record.path("sequence").asLong(), "records are sequenced 1, 2, 3, ...");
    assertFalse(record.path("reset").asBoolean(), "the agent never resets a counter");
    for (JsonNode file : record.path("files").values()) {
      assertTrue(
          file.path("content").isMissingNode() || file.path("content").isNull(),
          "a record carries no source: " + file.path("path").asString());
      assertFalse(file.path("counts").isEmpty(), "a record lists only files whose counts rose");
    }
  }

  private void run(Lap lap) {
    try (HttpClient client = HttpClient.create(embeddedServer.getURL())) {
      BlockingHttpClient blocking = client.toBlocking();
      for (int i = 0; i < lap.alpha; i++) {
        assertEquals("alpha", blocking.retrieve("/alpha"));
      }
      for (int i = 0; i < lap.beta; i++) {
        assertEquals("beta", blocking.retrieve("/beta"));
      }
      for (int i = 0; i < lap.repeatCalls; i++) {
        assertEquals(
            "a".repeat(lap.repeatTimes), blocking.retrieve("/alpha/repeat/" + lap.repeatTimes));
      }
    }
  }

  private long count(Map<String, Map<Integer, Long>> counts, String file, String marker) {
    return counts.entrySet().stream()
        .filter(entry -> entry.getKey().endsWith("|" + file))
        .mapToLong(entry -> entry.getValue().getOrDefault(markers.get(marker), 0L))
        .sum();
  }

  private static boolean hasFile(Map<String, Map<Integer, Long>> counts, String file) {
    return counts.keySet().stream().anyMatch(key -> key.endsWith("|" + file));
  }

  private void readMarkers(Path source) throws IOException {
    List<String> lines = Files.readAllLines(source);
    Pattern marker = Pattern.compile("// hotpath:([a-z-]+)");
    for (int i = 0; i < lines.size(); i++) {
      Matcher m = marker.matcher(lines.get(i));
      if (m.find()) {
        markers.put(m.group(1), i + 1);
      }
    }
  }

  private static List<JsonNode> journal(Path dir) throws IOException {
    Path jsonl = dir.resolve("report-deltas.jsonl");
    List<JsonNode> records = new ArrayList<>();
    if (Files.exists(jsonl)) {
      for (String line : Files.readAllLines(jsonl)) {
        if (!line.isBlank()) {
          records.add(MAPPER.readTree(line));
        }
      }
    }
    return records;
  }

  private static Map<String, Map<Integer, Long>> increments(JsonNode record) {
    return nonZeroCounts(record.path("files"));
  }

  /** Per file, the lines whose count rose and by how much. */
  private static Map<String, Map<Integer, Long>> difference(
      Map<String, Map<Integer, Long>> before, Map<String, Map<Integer, Long>> after) {
    Map<String, Map<Integer, Long>> grown = new HashMap<>();
    after.forEach((file, lines) ->
        lines.forEach((line, hits) -> {
          long rise = hits - before.getOrDefault(file, Map.of()).getOrDefault(line, 0L);
          assertTrue(rise >= 0, "a count went backwards in " + file + ":" + line);
          if (rise > 0) {
            grown.computeIfAbsent(file, k -> new HashMap<>()).put(line, rise);
          }
        }));
    return grown;
  }

  /** Non-zero counts per {@code project|path}. */
  private static Map<String, Map<Integer, Long>> nonZeroCounts(JsonNode files) {
    Map<String, Map<Integer, Long>> counts = new HashMap<>();
    for (JsonNode file : files.values()) {
      Map<Integer, Long> lines = new HashMap<>();
      for (Map.Entry<String, JsonNode> entry : file.path("counts").properties()) {
        if (entry.getValue().asLong() != 0L) {
          lines.put(Integer.parseInt(entry.getKey()), entry.getValue().asLong());
        }
      }
      if (!lines.isEmpty()) {
        counts.put(key(file), lines);
      }
    }
    return counts;
  }

  private static String key(JsonNode file) {
    return file.path("project").asString() + "|" + file.path("path").asString();
  }

  /** The counts-only snapshot one flush leaves in {@code report.json}. */
  private record Snapshot(
      String runId,
      String state,
      long watermark,
      boolean carriesSource,
      Map<String, Map<Integer, Long>> counts,
      JsonNode files) {

    static Snapshot read(Path dir) throws IOException {
      JsonNode json = MAPPER.readTree(Files.readString(dir.resolve("report.json")));
      String runId = json.path("measurements").path("runId").asString();
      boolean carriesSource = false;
      for (JsonNode file : json.path("files").values()) {
        carriesSource |= !(file.path("content").isMissingNode() || file.path("content").isNull());
      }
      return new Snapshot(
          runId,
          json.path("snapshotState").asString(),
          json.path("deltaWatermarks").path(runId).asLong(),
          carriesSource,
          nonZeroCounts(json.path("files")),
          json.path("files"));
    }

    List<Integer> inventory(String path) {
      List<Integer> lines = new ArrayList<>();
      for (JsonNode file : files.values()) {
        if (file.path("path").asString().endsWith(path)) {
          file.path("instrumentedLineNumbers").values().forEach(line -> lines.add(line.asInt()));
        }
      }
      return lines;
    }
  }
}
