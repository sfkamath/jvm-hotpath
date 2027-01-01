package io.github.sfkamath.jvmhotpath.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.sfkamath.jvmhotpath.scheduled.ScheduledApp;
import io.github.sfkamath.jvmhotpath.scheduled.Ticker;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code keepAlive=true} exists so a scheduled-only application, whose scheduler threads are
 * daemons, keeps running after {@code main} returns. It must do so without the live server.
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

  @Test
  void keepAliveWithoutAServerKeepsTheScheduledAppRunningUntilSigterm() throws Exception {
    process =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-javaagent:"
                    + pluginAgentJar()
                    + "=keepAlive=true,flushInterval=0,output="
                    + dir.resolve("report.html")
                    + ",packages=io.github.sfkamath.jvmhotpath.scheduled,sourcepath="
                    + Path.of("src/main/java").toAbsolutePath(),
                "-cp",
                System.getProperty("java.class.path"),
                ScheduledApp.class.getName())
            .redirectErrorStream(true)
            .redirectOutput(dir.resolve("process.log").toFile())
            .start();

    awaitLog(ScheduledApp.MAIN_RETURNED);
    long ticks = ticks();
    assertFalse(
        process.waitFor(ALIVE_MILLIS, TimeUnit.MILLISECONDS),
        () -> "keepAlive=true must keep the JVM running after main returns: " + log());
    assertTrue(ticks() > ticks, () -> "the scheduler keeps working: " + log());

    process.destroy();

    assertTrue(process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS), this::log);
    assertEquals(143, process.exitValue(), this::log);
    String state =
        new ObjectMapper()
            .readTree(Files.readString(dir.resolve("report.json")))
            .path("snapshotState")
            .asText();
    assertEquals("FINAL", state, "SIGTERM still writes the final report");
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
