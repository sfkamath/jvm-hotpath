package io.github.sfkamath.jvmhotpath.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.sfkamath.jvmhotpath.scheduled.ScheduledApp;
import io.github.sfkamath.jvmhotpath.scheduled.Ticker;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.ObjectMapper;

/**
 * Whether a scheduled-only Spring application keeps running after {@code main} returns, with and
 * without virtual threads and the agent's {@code keepAlive}, which only holds the JVM while the
 * live report server runs.
 */
@DisabledOnOs(value = OS.WINDOWS, disabledReason = "destroy() sends no SIGTERM on Windows")
class ScheduledKeepAliveIT {
  private static final long TIMEOUT_SECONDS = 30;
  private static final long ALIVE_MILLIS = 3_000;

  @TempDir Path dir;
  private Process process;

  @AfterEach
  void killLeftover() {
    if (process != null) {
      process.destroyForcibly();
    }
  }

  /**
   * On Java 21+, virtual threads make Spring's scheduler threads daemons, so only {@code keepAlive}
   * with the live server keeps that variant up. On Java 17, Spring falls back to platform threads.
   */
  @ParameterizedTest(name = "virtualRequested={0}, keepAlive={1}, port={2}")
  @CsvSource({
    "true,true,true",
    "true,true,false",
    "true,false,false",
    "false,true,false",
    "false,false,false"
  })
  void scheduledAppStaysUpOnlyWhenSomethingHoldsTheJvm(
      boolean virtualRequested, boolean keepAlive, boolean port) throws Exception {
    String server = "";
    if (port) {
      // A chosen port: port 0 makes the server write .hotpath-port into the working directory.
      try (ServerSocket free = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
        server = ",port=" + free.getLocalPort();
      }
    }
    process =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-javaagent:"
                    + pluginAgentJar()
                    + "=keepAlive="
                    + keepAlive
                    + server
                    + ",flushInterval=0,output="
                    + dir.resolve("report.html")
                    + ",packages=io.github.sfkamath.jvmhotpath.scheduled,sourcepath="
                    + Path.of("src/main/java").toAbsolutePath(),
                "-cp",
                System.getProperty("java.class.path"),
                ScheduledApp.class.getName(),
                "--spring.threads.virtual.enabled=" + virtualRequested)
            .redirectErrorStream(true)
            .redirectOutput(dir.resolve("process.log").toFile())
            .start();

    awaitLog(ScheduledApp.MAIN_RETURNED);
    long ticks = ticks();
    if (keepAlive && !port) {
      awaitLog("Ignoring keepAlive");
    }
    boolean virtualScheduler = virtualRequested && Runtime.version().feature() >= 21;
    if ((keepAlive && port) || !virtualScheduler) {
      assertFalse(
          process.waitFor(ALIVE_MILLIS, TimeUnit.MILLISECONDS),
          () -> "the JVM must keep running after main returns: " + log());
      assertTrue(ticks() > ticks, () -> "the scheduler keeps working: " + log());
      process.destroy();
      assertTrue(process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS), this::log);
      assertEquals(143, process.exitValue(), this::log);
    } else {
      assertTrue(
          process.waitFor(ALIVE_MILLIS, TimeUnit.MILLISECONDS),
          () -> "with only daemon threads left, the JVM exits after main returns: " + log());
      assertEquals(0, process.exitValue(), this::log);
    }
    String state =
        new ObjectMapper()
            .readTree(Files.readString(dir.resolve("report.json")))
            .path("snapshotState")
            .asString();
    assertEquals("FINAL", state, "the final report is written either way");
  }

  /** The agent jar the Maven or Gradle plugin attached to this JVM. */
  private static String pluginAgentJar() {
    String arg =
        ManagementFactory.getRuntimeMXBean().getInputArguments().stream()
            .filter(a -> a.startsWith("-javaagent:") && a.contains("jvm-hotpath-agent"))
            .findFirst()
            .orElseThrow(() -> new IllegalStateException("no jvm-hotpath agent attached"));
    String jar = arg.substring("-javaagent:".length());
    int options = jar.indexOf('=');
    return options < 0 ? jar : jar.substring(0, options);
  }

  private void awaitLog(String line) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
    while (!log().contains(line)) {
      assertTrue(process.isAlive() && System.nanoTime() < deadline, this::log);
      Thread.sleep(50);
    }
  }

  private long ticks() {
    return log().lines().filter(l -> l.startsWith(Ticker.TICK)).count();
  }

  private String log() {
    try {
      return Files.readString(dir.resolve("process.log"));
    } catch (IOException e) {
      return "no process log: " + e.getMessage();
    }
  }
}
