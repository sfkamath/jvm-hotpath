package io.github.sfkamath.jvmhotpath;

import static io.github.sfkamath.jvmhotpath.ClassPathEntries.location;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.lifecycle.Isolated;
import com.example.lifecycle.LifecycleProbe;
import com.example.lifecycle.UnmeasuredProbe;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** Whether a JVM carrying the packaged agent terminates when, and only when, it should. */
class AgentLifecycleIT {
  private static final long TIMEOUT_SECONDS = 30;

  @TempDir Path workDir;
  private Process process;

  @AfterEach
  void killLeftover() {
    if (process != null) {
      process.destroyForcibly();
    }
  }

  @Test
  void exitsWithoutServerOrKeepAlive() throws Exception {
    launch("keepAlive=false");

    assertExits(0);
  }

  @Test
  void exitsWithServerWhenKeepAliveIsOff() throws Exception {
    launch("port=0,keepAlive=false");

    assertExits(0);
    assertTrue(log().contains("Hotpath HTTP Server started on port"), this::log);
    assertFinalReport();
  }

  @Test
  void exitsWhenTheServerCannotStart() throws Exception {
    try (ServerSocket taken = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      launch("port=" + taken.getLocalPort() + ",keepAlive=true");

      assertExits(0);
      assertTrue(log().contains("Failed to start Hotpath HTTP Server"), this::log);
    }
  }

  @Test
  @DisabledOnOs(value = OS.WINDOWS, disabledReason = "destroy() sends no SIGTERM on Windows")
  void keepAliveServesUntilSigtermThenWritesTheFinalReport() throws Exception {
    launch("port=0,keepAlive=true");
    awaitProbeFinished();

    assertTrue(!process.waitFor(2, TimeUnit.SECONDS), "keepAlive=true must pin the JVM");
    int port = Integer.parseInt(Files.readString(workDir.resolve(".hotpath-port")));
    try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), port)) {
      assertTrue(socket.isConnected());
    }

    process.destroy();

    assertExits(143);
    assertFinalReport();
  }

  /** A page opened from disk has no address of its own, so it must already name the server. */
  @Test
  void theInitialPageNamesTheLiveServer() throws Exception {
    launch("port=0,keepAlive=true");
    awaitProbeFinished();

    String port = Files.readString(workDir.resolve(".hotpath-port"));
    String page = Files.readString(workDir.resolve("report.html"));
    assertTrue(
        page.contains("window.REPORT_SERVER = \"http://127.0.0.1:" + port + "\""), this::log);
  }

  @Test
  void renderingFromRunsExitsWithAnErrorWhenItFails() throws Exception {
    launchRenderer(List.of("--from-runs=report.html"));

    assertExits(1);
    assertTrue(log().contains("No saved runs in"), this::log);
  }

  /**
   * Surefire and some IDEs put one jar on the classpath and list the real entries in its manifest.
   */
  @Test
  void aClassThatNeverLoadsIsReportedWhenTheClasspathIsInAManifest() throws Exception {
    copyClass(LifecycleProbe.class.getName());
    copyClass(Isolated.class.getName());

    launch("append=false", manifestJar("launcher.jar"), List.of(), LifecycleProbe.class);

    assertExits(0);
    JsonNode unused = reportedFile("Isolated");
    assertTrue(unused.path("instrumentedLines").asInt() > 0, this::log);
    assertEquals(0, unused.path("coveredLines").asInt(-1));
  }

  /** The launcher names its jar at random, which says nothing about what was measured. */
  @Test
  void runsLaunchedThroughDifferentManifestJarsAppendToOneReport() throws Exception {
    copyClass(LifecycleProbe.class.getName());

    for (String name : List.of("launcher-1.jar", "launcher-2.jar")) {
      launch("append=true", manifestJar(name), List.of(), LifecycleProbe.class);
      assertExits(0);
    }

    List<Long> counts = new ArrayList<>();
    reportedFile("LifecycleProbe").path("counts").forEach(count -> counts.add(count.asLong()));
    assertTrue(counts.contains(2L * LifecycleProbe.TICKS), () -> counts + ": " + log());
  }

  private Path manifestJar(String name) throws IOException {
    Manifest manifest = new Manifest();
    manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
    manifest.getMainAttributes().put(Attributes.Name.CLASS_PATH, workDir.toUri().toString());
    Path jar = workDir.resolve(name);
    new JarOutputStream(Files.newOutputStream(jar), manifest).close();
    return jar;
  }

  /** Both classes run, so listing their lines as never executed would be false. */
  @Test
  void classesThatRanWithoutCountersAreReportedAsNotMeasured() throws Exception {
    copyClass(UnmeasuredProbe.class.getName());
    copyClass(LifecycleProbe.class.getName());
    copyClass(Isolated.class.getName());
    Files.write(workDir.resolve("com/example/lifecycle/Oversized.class"), oversized());
    // With a source path set, only classes whose source is on it are in scope.
    Files.writeString(
        workDir.resolve("com/example/lifecycle/Oversized.java"), "class Oversized {}\n");
    for (int run = 0; run < 2; run++) {
      launch("append=true", workDir, List.of(), UnmeasuredProbe.class);
      assertExits(0);
      assertTrue(log().contains("isolated ran"), this::log);

      for (String name : List.of("Isolated", "Oversized")) {
        JsonNode file = reportedFile(name);
        assertTrue(file.path("unmeasuredLineNumbers").size() > 0, () -> name + ": " + log());
        assertEquals(0, file.path("instrumentedLineNumbers").size(), name);
        assertEquals(0, file.path("instrumentedLines").asInt(), name);
        assertTrue(file.path("coveragePct").isMissingNode(), name);
      }
      assertEquals(
          "class loader java.net.URLClassLoader cannot see the agent",
          reportedFile("Isolated").path("unmeasuredReason").asText());
      assertTrue(
          reportedFile("Oversized").path("unmeasuredReason").asText().contains("Method too large"),
          this::log);
      JsonNode loads =
          new ObjectMapper().readTree(workDir.resolve("report.json").toFile()).path("classLoads");
      // Each run adds its own loads, two of them without counters.
      assertEquals(2 * (run + 1), loads.path("loaded").asInt() - loads.path("measured").asInt());
      assertTrue(loads.path("measured").asInt() > run, loads::toString);
      JsonNode measured = reportedFile("UnmeasuredProbe");
      assertTrue(measured.path("unmeasuredReason").isMissingNode());
      assertTrue(measured.path("coveredLines").asInt() > 0);
      assertTrue(measured.path("unmeasuredLineNumbers").isMissingNode());
    }
  }

  private JsonNode reportedFile(String type) throws IOException {
    JsonNode report = new ObjectMapper().readTree(workDir.resolve("report.json").toFile());
    for (JsonNode file : report.path("files")) {
      if (file.path("path").asText().equals("com/example/lifecycle/" + type + ".java")) return file;
    }
    throw new AssertionError(type + " is not in the report: " + log());
  }

  /** A method within the 64 KB limit that a counter on each of its lines takes past it. */
  private static byte[] oversized() {
    ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
    writer.visit(
        Opcodes.V11,
        Opcodes.ACC_PUBLIC,
        "com/example/lifecycle/Oversized",
        null,
        "java/lang/Object",
        null);
    MethodVisitor run =
        writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "run", "()V", null, null);
    run.visitCode();
    for (int line = 1; line <= 9_000; line++) {
      Label start = new Label();
      run.visitLabel(start);
      run.visitLineNumber(line, start);
      run.visitInsn(Opcodes.NOP);
    }
    run.visitInsn(Opcodes.RETURN);
    run.visitMaxs(0, 0);
    run.visitEnd();
    writer.visitEnd();
    return writer.toByteArray();
  }

  private void copyClass(String name) throws IOException, URISyntaxException {
    String entry = name.replace('.', '/') + ".class";
    Path destination = workDir.resolve(entry);
    Files.createDirectories(destination.getParent());
    Files.copy(location(LifecycleProbe.class).resolve(entry), destination);
  }

  private void launchRenderer(List<String> args) throws IOException, URISyntaxException {
    List<String> command =
        new ArrayList<>(
            List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-jar",
                location(ExecutionCounterAgent.class).toString()));
    command.addAll(args);
    process =
        new ProcessBuilder(command)
            .directory(workDir.toFile())
            .redirectErrorStream(true)
            .redirectOutput(workDir.resolve("process.log").toFile())
            .start();
  }

  private void launch(String options) throws IOException, URISyntaxException {
    launch(options, location(LifecycleProbe.class), List.of(), LifecycleProbe.class);
  }

  private void launch(String options, Path classPath, List<String> vmArgs, Class<?> application)
      throws IOException, URISyntaxException {
    // Failsafe runs from the module directory.
    Path sources = Path.of("src", "test", "java").toAbsolutePath();
    String agentArgs =
        options
            + ",flushInterval=0,output=report.html,packages=com.example.lifecycle,sourcepath="
            + sources
            + File.pathSeparator
            + workDir;
    List<String> command = new ArrayList<>();
    command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
    command.addAll(vmArgs);
    command.addAll(
        List.of(
            "-javaagent:" + location(ExecutionCounterAgent.class) + "=" + agentArgs,
            "-cp",
            classPath.toString(),
            application.getName()));
    process =
        new ProcessBuilder(command)
            .directory(workDir.toFile())
            .redirectErrorStream(true)
            .redirectOutput(workDir.resolve("process.log").toFile())
            .start();
  }

  private void awaitProbeFinished() throws IOException, InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
    while (!log().contains(LifecycleProbe.FINISHED)) {
      assertTrue(process.isAlive() && System.nanoTime() < deadline, this::log);
      Thread.sleep(50);
    }
  }

  private void assertExits(int status) throws InterruptedException {
    assertTrue(process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS), () -> "Still running: " + log());
    assertEquals(status, process.exitValue(), this::log);
  }

  /** The final snapshot, carrying what the application executed. */
  private void assertFinalReport() throws IOException {
    JsonNode report = new ObjectMapper().readTree(workDir.resolve("report.json").toFile());
    assertEquals("FINAL", report.path("snapshotState").asText());
    List<Long> counts = new ArrayList<>();
    for (JsonNode file : report.path("files")) {
      if (file.path("path").asText().equals("com/example/lifecycle/LifecycleProbe.java")) {
        file.path("counts").forEach(count -> counts.add(count.asLong()));
      }
    }
    assertTrue(counts.contains((long) LifecycleProbe.TICKS), () -> "Probe counts: " + counts);
  }

  private String log() {
    try {
      return Files.readString(workDir.resolve("process.log"));
    } catch (IOException e) {
      return "no process log: " + e.getMessage();
    }
  }
}
