package io.github.sfkamath.jvmhotpath;

import io.github.sfkamath.jvmhotpath.server.HotpathServer;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.jar.JarFile;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Java agent that instruments classes to count line executions. */
public final class ExecutionCounterAgent {

  private static final Logger LOGGER = Logger.getLogger(ExecutionCounterAgent.class.getName());

  private String[] includePackages = new String[0];
  private String[] excludePackages = new String[0];
  private String outputFile = HotpathOption.OUTPUT.defaultValue();
  private String sourcePath = "";

  /**
   * Classpath the inventory scan walks. Defaults to {@code java.class.path}, which is enough for a
   * plain {@code java -cp} launch but not for a forked test worker whose real classpath is handed
   * to a child classloader — there the launcher must pass {@code classpath=} explicitly or whole
   * dependency modules silently get no denominator.
   */
  private String inventoryClassPath = "";

  private Set<String> availableSources = new HashSet<>();
  private volatile int flushInterval =
      Integer.parseInt(HotpathOption.FLUSH_INTERVAL.defaultValue());
  private volatile boolean verbose = Boolean.parseBoolean(HotpathOption.VERBOSE.defaultValue());
  private volatile boolean keepAlive =
      Boolean.parseBoolean(HotpathOption.KEEP_ALIVE.defaultValue());
  private volatile boolean append = Boolean.parseBoolean(HotpathOption.APPEND.defaultValue());
  private volatile boolean html = Boolean.parseBoolean(HotpathOption.HTML.defaultValue());
  private volatile int port = Integer.parseInt(HotpathOption.PORT.defaultValue());

  public static void main(String[] args) {
    if (args.length == 0) {
      LOGGER.info(
          "Usage: java -jar jvm-hotpath-agent.jar --data=<data.json> --output=<report.html>\n"
              + "   or: java -jar jvm-hotpath-agent.jar --from-runs=<report.html>");
      return;
    }

    for (String arg : args) {
      if (arg.startsWith("--from-runs=")) {
        renderFromRuns(arg.substring("--from-runs=".length()));
        return;
      }
    }

    String dataPath = null;
    String outputPath = "target/site/jvm-hotpath/execution-report.html";

    for (String arg : args) {
      if (arg.startsWith("--data=")) {
        dataPath = arg.substring(7);
      } else if (arg.startsWith("--output=")) {
        outputPath = arg.substring(9);
      }
    }

    if (dataPath == null) {
      LOGGER.severe("Error: --data argument is required.");
      return;
    }

    try {
      LOGGER.info("Regenerating report...");
      ReportGenerator.regenerateReport(dataPath, outputPath);
    } catch (Exception e) {
      LOGGER.log(Level.SEVERE, "Error regenerating report: " + e.getMessage(), e);
    }
  }

  private static void renderFromRuns(String reportPath) {
    try {
      LOGGER.info("Rendering report from saved runs...");
      ReportGenerator.renderFromRuns(reportPath);
    } catch (Exception e) {
      LOGGER.log(Level.SEVERE, "Error rendering report from saved runs: " + e.getMessage(), e);
      System.exit(1);
    }
  }

  public static void premain(String agentArgs, Instrumentation inst) {
    if (AgentHelp.isRequested(agentArgs)) {
      System.out.print(AgentHelp.text());
      System.out.flush();
      System.exit(0);
    }
    new ExecutionCounterAgent().init(agentArgs, inst);
  }

  void init(String agentArgs, Instrumentation inst) {
    LOGGER.info("=== JVM Hotpath Agent Starting ===");

    try {
      Path jarPath = ClassPathEntries.location(ExecutionCounterAgent.class);
      if (Files.isRegularFile(jarPath)) {
        inst.appendToSystemClassLoaderSearch(new JarFile(jarPath.toFile()));
      }
    } catch (Exception e) {
      LOGGER.log(
          Level.SEVERE, "Failed to append agent JAR to system class loader: " + e.getMessage(), e);
    }

    parseArguments(agentArgs);
    this.availableSources = SourcePathScanner.scan(sourcePath);

    /*
     * Build the coverage denominator from the classfiles on the classpath before anything is
     * instrumented. Without this, only classes the JVM happens to load have a denominator, and a
     * dependency class that is never called drops out of the report entirely instead of showing
     * as unused — which is the whole question a library-reach report is asked to answer.
     */
    long inventoryStart = System.currentTimeMillis();
    int inventoried =
        ClassFileInventoryScanner.scan(
            getInventoryClassPath(),
            availableSources,
            getIncludePackages(),
            getExcludePackages(),
            verbose);
    LOGGER.log(
        Level.INFO,
        "[INVENTORY] {0} classes inventoried in {1}ms",
        new Object[] {inventoried, System.currentTimeMillis() - inventoryStart});

    // Carried into the report so downstream tools inherit the package filter the build configured
    // here. Append mode folds only runs with the same scope and inventory classpath.
    ReportGenerator.setMeasurementSettings(
        append, getIncludePackages(), getExcludePackages(), getInventoryClassPath());

    inst.addTransformer(new ExecutionCountTransformer(this));

    // Started first, because the page below carries the server's address.
    HotpathServerHandle serverHandle = new HotpathServerHandle(port);

    /*
     * Publish an initial page before the application starts doing work. The periodic flush also
     * writes the live JSON/JSONL streams, but a run that exits or fails before the first interval
     * must still leave a browsable HTML report beside them.
     */
    try {
      if (append) {
        ReportGenerator.rehydrate(ReportPaths.resolve(outputFile).jsonPath);
      }
      ReportGenerator.generateHtmlReport(outputFile, sourcePath, verbose, true);
    } catch (InvalidPathException e) {
      LOGGER.log(Level.WARNING, "Could not create initial HTML report: " + e.getMessage());
    } catch (Exception e) {
      LOGGER.log(Level.WARNING, "Could not create initial HTML report: " + e.getMessage(), e);
    }

    FlushExecutor flushExecutor =
        new FlushExecutor(flushInterval, verbose, outputFile, sourcePath, LOGGER);
    ReportFinalizer reportFinalizer = new ReportFinalizer(outputFile, sourcePath, verbose);
    boolean serverRunning = HotpathServer.getPort() >= 0;
    if (keepAlive && !serverRunning) {
      LOGGER.warning(
          "keepAlive=true requires the live report server; set port=<n> (or port=0 for an"
              + " ephemeral port). Ignoring keepAlive.");
    }
    KeepAliveHandle keepAliveHandle = KeepAliveHandle.start(keepAlive && serverRunning);

    Runtime.getRuntime()
        .addShutdownHook(
            new Thread(
                () -> {
                  try (serverHandle;
                      reportFinalizer;
                      flushExecutor;
                      keepAliveHandle) {
                    // Resources close in reverse order: release the pin, flush, finalize, stop.
                  }
                },
                "JvmHotpath-Shutdown"));

    LOGGER.info("=== JVM Hotpath Agent Ready ===\n");
  }

  void parseArguments(String agentArgs) {
    if (agentArgs == null || agentArgs.trim().isEmpty()) {
      return;
    }

    String[] rawArgs = agentArgs.split(",", 0);
    List<String> args = new ArrayList<>();
    StringBuilder current = null;
    for (String rawArg : rawArgs) {
      String token = rawArg.trim();
      if (token.isEmpty()) {
        continue;
      }
      if (token.contains("=")) {
        if (current != null) {
          args.add(current.toString());
        }
        current = new StringBuilder(token);
      } else {
        if (current == null) {
          current = new StringBuilder(token);
        } else {
          current.append(",").append(token);
        }
      }
    }
    if (current != null) {
      args.add(current.toString());
    }

    for (String arg : args) {
      String[] parts = arg.split("=", 2);
      if (parts.length != 2) {
        continue;
      }
      String key = parts[0].trim();
      String value = parts[1].trim();

      Optional<HotpathOption> option = HotpathOption.of(key);
      if (option.isEmpty()) {
        if (verbose) {
          LOGGER.log(Level.FINE, "Unknown agent argument: {0}={1}", new Object[] {key, value});
        }
        continue;
      }

      switch (option.orElseThrow()) {
        case PACKAGES:
          includePackages = packagePrefixes(value);
          break;
        case EXCLUDE:
          excludePackages = packagePrefixes(value);
          break;
        case OUTPUT:
          outputFile = value;
          break;
        case SOURCEPATH:
          sourcePath = value;
          break;
        case CLASSPATH:
          inventoryClassPath = value;
          break;
        case EXCLUSIONS:
          InstrumentationFilter.setGeneratedMarkers(
              InstrumentationExclusions.generatedMarkers(Path.of(value)));
          break;
        case PROJECT_GRAPH:
          ReportGenerator.setProjectGraphPath(value);
          break;
        case FLUSH_INTERVAL:
          flushInterval = Integer.parseInt(value);
          break;
        case VERBOSE:
          verbose = Boolean.parseBoolean(value);
          break;
        case KEEP_ALIVE:
          keepAlive = Boolean.parseBoolean(value);
          break;
        case APPEND:
          append = Boolean.parseBoolean(value);
          break;
        case DELTAS_ONLY:
          ReportGenerator.setDeltasOnly(Boolean.parseBoolean(value));
          break;
        case HTML:
          html = Boolean.parseBoolean(value);
          ReportGenerator.setHtmlReport(html);
          break;
        case PORT:
          port = Integer.parseInt(value);
          break;
        default:
          // A plugin-only option is the build plugin's to act on; the agent has nothing to do.
          break;
      }
    }
  }

  private static String[] packagePrefixes(String value) {
    return Arrays.stream(value.split(",", 0))
        .map(packageName -> packageName.trim().replace('.', '/'))
        .filter(packageName -> !packageName.isEmpty())
        .toArray(String[]::new);
  }

  ClassFileTransformer getTransformer() {
    return new ExecutionCountTransformer(this);
  }

  Set<String> getAvailableSources() {
    return availableSources;
  }

  List<String> getIncludePackages() {
    return Arrays.asList(includePackages);
  }

  List<String> getExcludePackages() {
    return Arrays.asList(excludePackages);
  }

  int getFlushInterval() {
    return flushInterval;
  }

  String getOutputFile() {
    return outputFile;
  }

  String getSourcePath() {
    return sourcePath;
  }

  /** The classpath to inventory: the explicit {@code classpath=} argument, else the JVM's own. */
  String getInventoryClassPath() {
    return ClassPathEntries.withManifestEntries(
        inventoryClassPath.isEmpty() ? System.getProperty("java.class.path") : inventoryClassPath);
  }

  boolean isVerbose() {
    return verbose;
  }

  boolean isKeepAlive() {
    return keepAlive;
  }
}
