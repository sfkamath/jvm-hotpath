package io.github.sfkamath.jvmhotpath.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.stream.Stream;
import org.apache.maven.executor.ExecutorRequest;
import org.apache.maven.executor.forked.ForkedMavenExecutor;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** Runs the existing reactor and Gradle suites against each selected JDK. */
@Execution(ExecutionMode.SAME_THREAD)
class HotpathMatrixTest {
  private static final String TEST_VERSION = "0.0.0-matrix-test-SNAPSHOT";
  private static final String MICRONAUT_FIXTURE = "integration-tests-micronaut";

  static Stream<Path> javaHomes() {
    return Arrays.stream(System.getProperty("matrix.java.homes").split(","))
        .map(String::strip)
        .map(home -> Path.of(home).toAbsolutePath().normalize());
  }

  @ParameterizedTest(name = "Hotpath on {0}")
  @MethodSource("javaHomes")
  void buildsMavenAndGradle(Path javaHome, @TempDir Path scratch) throws Exception {
    Path checkout = Path.of(System.getProperty("matrix.project")).toRealPath();
    Path repository = Files.createDirectory(scratch.resolve("repository"));
    assertTrue(Files.isExecutable(javaHome.resolve("bin/java")), "Invalid JDK: " + javaHome);
    Properties release = new Properties();
    try (var input = Files.newInputStream(javaHome.resolve("release"))) {
      release.load(input);
    }
    int javaVersion =
        Runtime.Version.parse(release.getProperty("JAVA_VERSION").replace("\"", "")).feature();
    boolean quality = javaVersion >= 17 && Boolean.getBoolean("matrix.quality");
    maven(checkout, javaHome, repository, quality);
    if (javaVersion >= 17 && Boolean.getBoolean("matrix.gradle")) {
      gradle(checkout, javaHome, repository, "gradle-plugin", "build");
      gradle(checkout, javaHome, repository, "integration-tests-spring", "test");
      gradle(checkout, javaHome, repository, "integration-tests-spring-4", "test");
      gradle(checkout, javaHome, repository, MICRONAUT_FIXTURE, "test");
      if (javaVersion >= 25) {
        gradle(checkout, javaHome, repository, "integration-tests-micronaut-5", "test");
      }
      compareProjectGraphs(checkout);
    }
  }

  private static void maven(Path checkout, Path javaHome, Path repository, boolean quality)
      throws IOException {
    List<String> args = new ArrayList<>(List.of("--batch-mode", "--no-transfer-progress"));
    args.add("-Dmaven.repo.local=" + repository);
    args.add("-Dmaven.repo.local.tail=" + System.getProperty("matrix.repository.tail"));
    args.add("-Drevision=" + TEST_VERSION);
    if (quality) args.add("-Pquality");
    if (!Boolean.getBoolean("matrix.verbose")) args.add("--quiet");
    args.addAll(List.of("clean", "install"));
    try (var executor = new ForkedMavenExecutor(Path.of(System.getProperty("matrix.maven.home")))) {
      int exit =
          executor
              .execute(
                  ExecutorRequest.mavenBuilder()
                      .cwd(checkout)
                      .arguments(args)
                      .environmentVariables(
                          Map.of(
                              "JAVA_HOME", javaHome.toString(),
                              "MAVEN_SKIP_RC", "true",
                              "MAVEN_ARGS", "",
                              "MAVEN_OPTS", ""))
                      .stdOut(System.out)
                      .stdErr(System.err)
                      .build())
              .exitCode()
              .orElse(-1);
      assertEquals(0, exit, "Maven reactor on " + javaHome);
    }
  }

  private static void gradle(
      Path checkout, Path javaHome, Path repository, String project, String task)
      throws IOException, InterruptedException {
    var builder =
        new ProcessBuilder(
                checkout.resolve("gradlew").toString(),
                "clean", task, "--no-daemon",
                "-Dmaven.repo.local=" + repository, "-PpluginVersion=" + TEST_VERSION)
            .directory(checkout.resolve(project).toFile());
    builder.environment().put("JAVA_HOME", javaHome.toString());
    builder.environment().put("JVM_HOTPATH_USE_MAVEN_LOCAL_AGENT", "true");
    run(builder, "Gradle " + project + ":" + task + " on " + javaHome);
  }

  private static void compareProjectGraphs(Path checkout) throws IOException, InterruptedException {
    Path fixture = checkout.resolve(MICRONAUT_FIXTURE);
    Path maven = fixture.resolve("target/site/jvm-hotpath");
    Path gradle = fixture.resolve("build/site/jvm-hotpath");
    var builder =
        new ProcessBuilder(
            checkout.resolve("scripts/compare-project-graphs.sh").toString(),
            maven.resolve("execution-project-graph.json").toString(),
            maven.resolve("execution-report.json").toString(),
            gradle.resolve("execution-project-graph.json").toString(),
            gradle.resolve("execution-report.json").toString());
    run(builder, "Micronaut Maven/Gradle project graphs");
  }

  private static void run(ProcessBuilder builder, String description)
      throws IOException, InterruptedException {
    var process = builder.redirectErrorStream(true).start();
    try (var output = process.getInputStream()) {
      output.transferTo(System.out);
      assertEquals(0, process.waitFor(), description);
    } finally {
      process.destroy();
    }
  }
}
