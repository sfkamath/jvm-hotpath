package io.github.sfkamath.jvmhotpath;

import io.avaje.json.JsonAdapter;
import io.avaje.json.JsonReader;
import io.avaje.json.JsonWriter;
import io.avaje.jsonb.Json;
import io.avaje.jsonb.JsonType;
import io.avaje.jsonb.Jsonb;
import io.avaje.jsonb.Types;
import io.github.sfkamath.jvmhotpath.report.ClassLoads;
import io.github.sfkamath.jvmhotpath.report.DeltaPayload;
import io.github.sfkamath.jvmhotpath.report.FileData;
import io.github.sfkamath.jvmhotpath.report.MeasurementData;
import io.github.sfkamath.jvmhotpath.report.ReportPayload;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** JSON format shared by saved reports, rendered pages, journals and the build plugins. */
@Json.Import({
  ReportPayload.class,
  DeltaPayload.class,
  FileData.class,
  ClassLoads.class,
  MeasurementData.class,
  ProjectGraph.class,
  ProjectGraph.Node.class,
  ProjectGraph.Edge.class
})
final class ReportJson {
  private static final Jsonb JSON =
      Jsonb.builder()
          .strictPropertyNames(true)
          .parserMaxStringBuffer(20_000_000)
          .add(
              Types.newParameterizedType(Map.class, Integer.class, Long.class),
              new LineCountsAdapter())
          .build();
  private static final JsonType<ReportPayload> SNAPSHOT = JSON.type(ReportPayload.class);
  private static final JsonType<DeltaPayload> DELTA = JSON.type(DeltaPayload.class);
  private static final JsonType<List<FileData>> FILES = JSON.type(Types.listOf(FileData.class));
  private static final JsonType<ProjectGraph> GRAPH = JSON.type(ProjectGraph.class);

  private ReportJson() {}

  static String encodeSnapshot(ReportPayload payload) throws IOException {
    return encode(SNAPSHOT, payload);
  }

  static ReportPayload readSnapshot(Path path) throws IOException {
    try (JsonReader reader = JSON.reader(Files.readString(path))) {
      if (reader.currentToken() == JsonReader.Token.BEGIN_ARRAY) {
        return new ReportPayload(System.currentTimeMillis(), FILES.fromJson(reader));
      }
      return SNAPSHOT.fromJson(reader);
    } catch (RuntimeException e) {
      throw new IOException("Cannot decode report snapshot " + path, e);
    }
  }

  static String encodeDelta(DeltaPayload delta) throws IOException {
    return encode(DELTA, delta);
  }

  static boolean matchesDelta(String record, String runId, long sequence) throws IOException {
    try (JsonReader reader = JSON.reader(record)) {
      if (reader.currentToken() != JsonReader.Token.BEGIN_OBJECT) return false;
      String actualRunId = null;
      long actualSequence = 0;
      reader.beginObject();
      while (reader.hasNextField()) {
        switch (reader.nextField()) {
          case "runId":
            actualRunId = reader.readString();
            break;
          case "sequence":
            actualSequence = reader.readLong();
            break;
          default:
            reader.skipValue();
        }
      }
      reader.endObject();
      return runId.equals(actualRunId) && sequence == actualSequence;
    } catch (RuntimeException e) {
      throw new IOException("Cannot decode report journal record", e);
    }
  }

  static String encodeProjectGraph(ProjectGraph graph) throws IOException {
    return encode(GRAPH, graph);
  }

  static ProjectGraph readProjectGraph(Path path) throws IOException {
    try {
      return GRAPH.fromJson(Files.readString(path));
    } catch (RuntimeException e) {
      throw new IOException("Cannot decode project graph " + path, e);
    }
  }

  private static <T> String encode(JsonType<T> type, T value) throws IOException {
    try {
      return type.toJson(value);
    } catch (RuntimeException e) {
      throw new IOException("Cannot encode report JSON", e);
    }
  }

  /** Writes numeric source lines as JSON object keys and reads them back as integers. */
  private static final class LineCountsAdapter implements JsonAdapter<Map<Integer, Long>> {
    @Override
    public void toJson(JsonWriter writer, Map<Integer, Long> counts) {
      writer.beginObject();
      counts.forEach((line, count) -> {
        writer.name(line.toString());
        writer.value(count);
      });
      writer.endObject();
    }

    @Override
    public Map<Integer, Long> fromJson(JsonReader reader) {
      if (reader.isNullValue()) return Map.of();
      Map<Integer, Long> counts = new HashMap<>();
      reader.beginObject();
      while (reader.hasNextField()) {
        int line = Integer.parseInt(reader.nextField());
        counts.put(line, reader.readLong());
      }
      reader.endObject();
      return counts;
    }
  }
}
