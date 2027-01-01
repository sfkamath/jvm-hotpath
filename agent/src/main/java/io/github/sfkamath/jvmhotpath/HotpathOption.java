package io.github.sfkamath.jvmhotpath;

import java.util.Optional;

/**
 * Every option of the agent and of the Maven and Gradle plugins, declared once with its description
 * and default. The agent's parser dispatches on the agent ones and the agent's initial values come
 * from {@link #defaultValue()}; {@link AgentHelp}, the Maven {@code help} goal and the Gradle
 * {@code hotpathHelp} task are generated from this enum, so an option cannot exist without being
 * documented and a documented default cannot differ from the one in effect. The plugins' own
 * javadoc points here instead of repeating it.
 */
public enum HotpathOption {
  PACKAGES(
      "packages",
      "<a.b,c.d>",
      "Packages to instrument (prefix match).",
      "all classes",
      "the project's own group, plus any configured"),
  EXCLUDE("exclude", "<a.b,c.d>", "Packages to leave out of instrumentation.", "none"),
  OUTPUT("output", "<file.html>", "Report path.", "target/site/jvm-hotpath/execution-report.html"),
  SOURCEPATH(
      "sourcepath",
      "<paths>",
      "Source roots (directories, .jar or .zip), path-separator delimited.",
      "none",
      "the project's source roots, plus any configured"),
  CLASSPATH(
      "classpath",
      "<paths>",
      "Classpath the coverage denominator is built from. Pass it when the launcher hides the\n"
          + "real one.",
      "the JVM's java.class.path",
      Scope.AGENT_ONLY),
  EXCLUSIONS(
      "exclusions",
      "<file.properties>",
      "Properties file whose generatedMarkers list adds class-name markers of generated classes\n"
          + "to skip, on top of the bundled ones.",
      "none"),
  PROJECT_GRAPH(
      "projectGraph",
      "<file>",
      "Project graph file to embed in the report. The plugins set it themselves.",
      "none",
      Scope.AGENT_ONLY),
  FLUSH_INTERVAL("flushInterval", "<sec>", "Regenerate the report every N seconds.", "0"),
  APPEND(
      "append",
      "<bool>",
      "true: accumulate counts across JVM runs. false: each run starts a fresh report and\n"
          + "delta stream.",
      "false"),
  DELTAS_ONLY(
      "deltasOnly",
      "<bool>",
      "true: write the output's zero-count base snapshot (the line inventory) once, shared only\n"
          + "by JVMs whose source fingerprints match, then append only each JVM's records: START,\n"
          + "LIVE deltas, FINAL at shutdown. No per-JVM contributions, merges, snapshot rewrites or\n"
          + "page, so parallel JVMs share one output and contend only for the journal append. Start\n"
          + "each run with an empty output directory.",
      "false"),
  KEEP_ALIVE(
      "keepAlive",
      "<bool>",
      "Keep the JVM alive after the application finishes, to watch it idle through the live\n"
          + "report server. Requires port=; ignored with a warning otherwise. Stop with\n"
          + "Ctrl-C/SIGTERM. See docs/keep-alive.md.",
      "false",
      "false"),
  HTML(
      "html",
      "<bool>",
      "false: skip the HTML page. The JSON, JSONP and delta files are still written, and the HTML\n"
          + "can be rendered after the run with --from-runs=<report.html>.",
      "true"),
  PORT("port", "<int>", "Live-report server port; -1 starts none.", "-1"),
  VERBOSE("verbose", "<bool>", "Extra instrumentation and flush logging.", "false"),
  INSTRUMENT_DURING_TESTS(
      "instrumentDuringTests",
      "<bool>",
      "Also attach the agent while the tests run (Surefire/Failsafe, Gradle test tasks), not only\n"
          + "on application runs. Your main code is measured either way. Replaces instrumentTests,\n"
          + "which is still read, with a deprecation warning.",
      "false",
      Scope.PLUGIN_ONLY),
  MAIN_CLASS(
      "mainClass",
      "<class>",
      "Main class hint for exec-maven-plugin; inferred from common properties when unset.",
      "inferred",
      Scope.PLUGIN_ONLY),
  INCLUDES(
      "includes",
      "<dependencies>",
      "Dependencies whose sources are resolved onto the sourcepath and optionally instrumented.",
      "none",
      Scope.PLUGIN_ONLY),
  PROPERTY_NAME(
      "propertyName",
      "<name>",
      "Maven property that receives the -javaagent string. Without instrumentDuringTests, argLine is\n"
          + "replaced by jvmHotpathAgentArg.",
      "argLine",
      Scope.PLUGIN_ONLY),
  SKIP("skip", "<bool>", "Skip the plugin entirely.", "false", Scope.PLUGIN_ONLY);

  /** Where an option can be set. */
  public enum Scope {
    /** Only on the {@code -javaagent} argument string. */
    AGENT_ONLY,
    /** On the agent argument string and through the Maven and Gradle plugins. */
    SHARED,
    /** Only in the plugins' configuration; never an agent argument. */
    PLUGIN_ONLY
  }

  private final String key;
  private final String valueHint;
  private final String description;
  private final String defaultValue;
  private final String pluginDefault;
  private final Scope scope;

  HotpathOption(String key, String valueHint, String description, String defaultValue) {
    this(key, valueHint, description, defaultValue, Scope.SHARED, null);
  }

  HotpathOption(
      String key, String valueHint, String description, String defaultValue, Scope scope) {
    this(key, valueHint, description, defaultValue, scope, null);
  }

  HotpathOption(
      String key, String valueHint, String description, String defaultValue, String pluginDefault) {
    this(key, valueHint, description, defaultValue, Scope.SHARED, pluginDefault);
  }

  HotpathOption(
      String key,
      String valueHint,
      String description,
      String defaultValue,
      Scope scope,
      String pluginDefault) {
    this.key = key;
    this.valueHint = valueHint;
    this.description = description;
    this.defaultValue = defaultValue;
    this.scope = scope;
    this.pluginDefault = pluginDefault;
  }

  /** The name used on the agent argument string and by the build plugins. */
  public String key() {
    return key;
  }

  /** A placeholder for the value, such as {@code <sec>}. */
  public String valueHint() {
    return valueHint;
  }

  /** What the option does; continuation lines are separated by a newline. */
  public String description() {
    return description;
  }

  /** The value in effect when the agent is given no such option. */
  public String defaultValue() {
    return defaultValue;
  }

  /** What the build plugins assume instead, or empty when they pass nothing different. */
  public Optional<String> pluginDefault() {
    return Optional.ofNullable(pluginDefault);
  }

  /**
   * The default in effect through the build plugins: their own where they differ, else the agent's.
   */
  public String effectivePluginDefault() {
    return pluginDefault().orElse(defaultValue);
  }

  /** Where the option can be set. */
  public Scope scope() {
    return scope;
  }

  /** Finds the option declared as {@code key}, whichever scope it has. */
  public static Optional<HotpathOption> of(String key) {
    for (HotpathOption option : values()) {
      if (option.key.equals(key)) {
        return Optional.of(option);
      }
    }
    return Optional.empty();
  }
}
