package io.github.sfkamath.jvmhotpath.gradle;

import io.github.sfkamath.jvmhotpath.AgentHelp;
import io.github.sfkamath.jvmhotpath.HotpathOption;
import io.github.sfkamath.jvmhotpath.ProjectGraph;
import java.beans.Introspector;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;
import org.gradle.api.Action;
import org.gradle.api.JavaVersion;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.Task;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.artifacts.component.ComponentIdentifier;
import org.gradle.api.artifacts.component.ModuleComponentIdentifier;
import org.gradle.api.artifacts.component.ProjectComponentIdentifier;
import org.gradle.api.artifacts.result.DependencyResult;
import org.gradle.api.artifacts.result.ResolvedComponentResult;
import org.gradle.api.artifacts.result.ResolvedDependencyResult;
import org.gradle.api.file.FileCollection;
import org.gradle.api.logging.Logger;
import org.gradle.api.plugins.JavaPlugin;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.Provider;
import org.gradle.api.provider.ProviderFactory;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.testing.Test;
import org.gradle.process.JavaForkOptions;

/**
 * Native Gradle plugin for JVM Hotpath.
 *
 * <p>Automatically attaches the JVM Hotpath agent to JavaExec tasks (and optionally Test tasks),
 * enabling real-time line-level execution frequency analysis.
 */
public class JvmHotpathPlugin implements Plugin<Project> {

  /**
   * Lists the {@code jvmHotpath { }} properties, split into those passed to the agent as the option
   * of the same name and plugin-only ones. All are optional; descriptions come from {@link
   * HotpathOption}.
   */
  static String extensionHelp() {
    List<HotpathOption> options =
        Arrays.stream(JvmHotpathExtension.class.getMethods())
            .filter(m -> Property.class.isAssignableFrom(m.getReturnType()))
            .filter(m -> !m.isAnnotationPresent(Deprecated.class))
            .map(m -> Introspector.decapitalize(m.getName().substring(3)))
            .sorted()
            .map(name -> HotpathOption.of(name).orElseThrow())
            .collect(Collectors.toList());
    StringBuilder text = new StringBuilder("Gradle plugin: jvmHotpath { } extension\n\n");
    appendGroup(
        text, "Optional, passed to the agent as the option of the same name", options, false);
    appendGroup(text, "Optional, plugin-only", options, true);
    return text.toString();
  }

  private static void appendGroup(
      StringBuilder text, String heading, List<HotpathOption> options, boolean pluginOnly) {
    text.append(heading).append(":\n");
    for (HotpathOption option : options) {
      if ((option.scope() == HotpathOption.Scope.PLUGIN_ONLY) == pluginOnly) {
        text.append(option.key())
            .append("\n    ")
            .append(AgentHelp.describe(option, true).replace("\n", "\n    "))
            .append('\n');
      }
    }
    text.append('\n');
  }

  /** {@code instrumentDuringTests}, or its deprecated old name {@code instrumentTests}, warning. */
  static boolean instrumentDuringTests(JvmHotpathExtension extension, Logger logger) {
    Property<Boolean> deprecated = extension.getInstrumentTests();
    if (deprecated.isPresent()) {
      logger.warn("jvm-hotpath: instrumentTests is deprecated; use instrumentDuringTests.");
      return extension.getInstrumentDuringTests().get() || deprecated.get();
    }
    return extension.getInstrumentDuringTests().get();
  }

  /** Creates a new instance of the plugin. */
  public JvmHotpathPlugin() {}

  @Override
  public void apply(Project project) {
    JvmHotpathExtension extension =
        project.getExtensions().create("jvmHotpath", JvmHotpathExtension.class);

    configureDefaults(project, extension);

    Configuration agentConfig = project.getConfigurations().create("jvmHotpathAgent");
    String agentVersion = loadPluginVersion();
    project
        .getDependencies()
        .add(agentConfig.getName(), "io.github.sfkamath:jvm-hotpath-agent:" + agentVersion);

    project
        .getTasks()
        .register(
            "hotpathHelp",
            task -> {
              task.setGroup("Help");
              task.setDescription(
                  "Prints the agent and plugin options, and a jq query for analysing"
                      + " execution-report.json from the terminal.");
              task.doLast(t -> {
                String reportPath = extension.getOutput().getOrElse("");
                String examplePath =
                    reportPath.isEmpty()
                        ? "path/to/execution-report.json"
                        : reportPath.replace(".html", ".json");
                t.getLogger().lifecycle("\n" + extensionHelp() + "\n" + AgentHelp.agentOnlyText());
                t.getLogger()
                    .lifecycle(
                        "\nJVM Hotpath — CLI Analysis"
                            + "\n--------------------------"
                            + "\nTop 20 hottest lines across all instrumented files:\n"
                            + "\n  jq '[.files[] | select((.counts | length) > 0)"
                            + " | {path: .path, counts: .counts | to_entries}"
                            + " | .counts[] as $c | {file: .path, line: $c.key|tonumber, hits: $c.value}]"
                            + " | sort_by(.hits) | reverse | .[0:20]' "
                            + examplePath
                            + "\n\nFor a full breakdown of the query see:"
                            + "\n  https://github.com/sfkamath/jvm-hotpath#cli-analysis-with-jq\n");
              });
            });

    project.afterEvaluate(p -> {
      if (extension.getSkip().get()) {
        p.getLogger().info("JVM Hotpath is skipped.");
        return;
      }

      FileCollection agentClasspath = agentConfig;
      File agentJar = resolveAgentJar(agentClasspath);

      if (agentJar == null || !agentJar.exists()) {
        throw new IllegalStateException(
            "Could not find jvm-hotpath-agent JAR. Ensure the dependency is resolvable.");
      }

      Path projectGraphPath = resolveProjectGraphPath(project, extension);
      String agentArgs = buildAgentArgs(project, extension, projectGraphPath);
      String fullAgentArg =
          "-javaagent:" + agentJar.getAbsolutePath() + (agentArgs.isEmpty() ? "" : "=" + agentArgs);

      p.getLogger().info("JVM Hotpath configured.");
      p.getLogger().info("Agent String: " + fullAgentArg);
      if (extension.getVerbose().get()) {
        p.getLogger().info("Packages: " + extension.getPackages().get());
        p.getLogger().info("Sourcepath: " + collectSourcePaths(project, extension));
      }

      if (instrumentDuringTests(extension, p.getLogger())) {
        configureTestTasks(
            p,
            fullAgentArg,
            projectGraphWriter(
                p,
                projectGraphPath,
                List.of("testRuntimeClasspath", "runtimeClasspath", "compileClasspath")));
      }
      configureJavaExecTasks(
          p,
          fullAgentArg,
          projectGraphWriter(p, projectGraphPath, List.of("runtimeClasspath", "compileClasspath")));
      warnIfJmhAsmIncompatible(p);
    });
  }

  /**
   * Each property's convention is its {@code jvm-hotpath.<key>} system property, else the default
   * declared in {@link HotpathOption}. String options have no literal default: unset is {@code ""}
   * and the plugin derives the value (packages from the group, output from the build directory).
   */
  private void configureDefaults(Project project, JvmHotpathExtension extension) {
    ProviderFactory providers = project.getProviders();
    text(providers, extension.getPackages(), HotpathOption.PACKAGES);
    text(providers, extension.getExclude(), HotpathOption.EXCLUDE);
    text(providers, extension.getExclusions(), HotpathOption.EXCLUSIONS);
    number(providers, extension.getFlushInterval(), HotpathOption.FLUSH_INTERVAL);
    text(providers, extension.getOutput(), HotpathOption.OUTPUT);
    text(providers, extension.getSourcepath(), HotpathOption.SOURCEPATH);
    flag(providers, extension.getVerbose(), HotpathOption.VERBOSE);
    flag(providers, extension.getKeepAlive(), HotpathOption.KEEP_ALIVE);
    flag(providers, extension.getHtml(), HotpathOption.HTML);
    number(providers, extension.getPort(), HotpathOption.PORT);
    flag(providers, extension.getAppend(), HotpathOption.APPEND);
    flag(providers, extension.getDeltasOnly(), HotpathOption.DELTAS_ONLY);
    flag(providers, extension.getInstrumentDuringTests(), HotpathOption.INSTRUMENT_DURING_TESTS);
    extension
        .getInstrumentTests()
        .convention(
            providers.systemProperty("jvm-hotpath.instrumentTests").map(Boolean::parseBoolean));
    flag(providers, extension.getSkip(), HotpathOption.SKIP);
  }

  private static Provider<String> systemProperty(ProviderFactory providers, HotpathOption option) {
    return providers.systemProperty("jvm-hotpath." + option.key());
  }

  private static void text(
      ProviderFactory providers, Property<String> property, HotpathOption option) {
    property.convention(systemProperty(providers, option).orElse(""));
  }

  private static void flag(
      ProviderFactory providers, Property<Boolean> property, HotpathOption option) {
    property.convention(
        systemProperty(providers, option)
            .map(Boolean::parseBoolean)
            .orElse(Boolean.parseBoolean(option.effectivePluginDefault())));
  }

  private static void number(
      ProviderFactory providers, Property<Integer> property, HotpathOption option) {
    property.convention(
        systemProperty(providers, option)
            .map(Integer::parseInt)
            .orElse(Integer.parseInt(option.effectivePluginDefault())));
  }

  private File resolveAgentJar(FileCollection classpath) {
    Set<File> resolved = classpath.getFiles();
    for (File f : resolved) {
      if (f.getName().startsWith("jvm-hotpath-agent") && f.getName().endsWith(".jar")) {
        return f;
      }
    }
    if (!resolved.isEmpty()) {
      return resolved.iterator().next();
    }
    return null;
  }

  private String buildAgentArgs(
      Project project, JvmHotpathExtension extension, Path projectGraphPath) {
    StringBuilder args = new StringBuilder();

    String packages = buildPackages(project, extension);
    if (!packages.isEmpty()) {
      args.append("packages=").append(packages);
    }

    String exclude = extension.getExclude().get();
    if (exclude != null && !exclude.isEmpty()) {
      if (args.length() > 0) {
        args.append(",");
      }
      args.append("exclude=").append(exclude);
    }

    String exclusions = extension.getExclusions().get();
    if (!exclusions.isEmpty()) {
      if (args.length() > 0) {
        args.append(",");
      }
      args.append("exclusions=").append(project.file(exclusions).getAbsolutePath());
    }

    int flushInterval = extension.getFlushInterval().get();
    if (flushInterval > 0) {
      if (args.length() > 0) {
        args.append(",");
      }
      args.append("flushInterval=").append(flushInterval);
    }

    String output = extension.getOutput().get();
    if (output != null && !output.isEmpty()) {
      if (args.length() > 0) {
        args.append(",");
      }
      args.append("output=").append(output);
    }

    String sourcepath = collectSourcePaths(project, extension);
    if (!sourcepath.isEmpty()) {
      if (args.length() > 0) {
        args.append(",");
      }
      args.append("sourcepath=").append(sourcepath);
    }

    if (projectGraphPath != null) {
      if (args.length() > 0) {
        args.append(",");
      }
      args.append("projectGraph=").append(projectGraphPath);
    }

    if (extension.getVerbose().get()) {
      if (args.length() > 0) {
        args.append(",");
      }
      args.append("verbose=true");
    }

    if (extension.getKeepAlive().get()) {
      if (args.length() > 0) {
        args.append(",");
      }
      args.append("keepAlive=true");
    }

    if (!extension.getHtml().get()) {
      if (args.length() > 0) {
        args.append(",");
      }
      args.append("html=false");
    }

    if (extension.getPort().get() >= 0) {
      if (args.length() > 0) {
        args.append(",");
      }
      args.append("port=").append(extension.getPort().get());
    }

    if (extension.getAppend().get()) {
      if (args.length() > 0) {
        args.append(",");
      }
      args.append("append=true");
    }

    if (extension.getDeltasOnly().get()) {
      if (args.length() > 0) {
        args.append(",");
      }
      args.append("deltasOnly=true");
    }

    return args.toString();
  }

  private Path resolveProjectGraphPath(Project project, JvmHotpathExtension extension) {
    try {
      File output = resolveOutputFile(project, extension);
      Path parent = output.toPath().toAbsolutePath().normalize().getParent();
      return (parent == null ? Path.of(".") : parent).resolve("execution-project-graph.json");
    } catch (Exception e) {
      project
          .getLogger()
          .warn("Could not resolve JVM Hotpath project graph path: {}", e.getMessage());
      return null;
    }
  }

  /**
   * Builds the graph-writing action at configuration time so nothing but serializable state and a
   * lazy {@link Provider} crosses into execution. Holding the {@link Project} itself would resolve
   * configurations from a task action and make the build configuration-cache incompatible.
   */
  private Action<Task> projectGraphWriter(
      Project project, Path graphPath, List<String> configurationNames) {
    Configuration configuration = findGraphConfiguration(project, configurationNames);
    Provider<ResolvedComponentResult> rootComponent =
        configuration == null
            ? null
            : configuration.getIncoming().getResolutionResult().getRootComponent();
    String fallbackRootId = "project " + project.getPath();
    String rootDirectoryName = project.getProjectDir().getName();
    Map<String, String> projectDirectoryNames = new LinkedHashMap<>();
    for (Project sibling : project.getRootProject().getAllprojects()) {
      projectDirectoryNames.put(sibling.getPath(), sibling.getProjectDir().getName());
    }
    return task ->
        writeProjectGraph(
            graphPath,
            rootComponent,
            fallbackRootId,
            rootDirectoryName,
            projectDirectoryNames,
            task.getLogger());
  }

  private static void writeProjectGraph(
      Path graphPath,
      Provider<ResolvedComponentResult> rootComponent,
      String fallbackRootId,
      String rootDirectoryName,
      Map<String, String> projectDirectoryNames,
      Logger logger) {
    if (graphPath == null) return;
    try {
      Files.deleteIfExists(graphPath);
      Map<String, ProjectGraph.Node> nodes = new LinkedHashMap<>();
      List<ProjectGraph.Edge> edges = new ArrayList<>();
      Set<String> edgeKeys = new LinkedHashSet<>();
      String rootId = fallbackRootId;

      if (rootComponent != null) {
        ResolvedComponentResult root = rootComponent.get();
        rootId = root.getId().getDisplayName();
        walkProjectGraph(
            root,
            rootId,
            rootDirectoryName,
            projectDirectoryNames,
            nodes,
            edges,
            edgeKeys,
            new HashSet<>());
      } else {
        addProjectNode(nodes, rootId, rootId, rootDirectoryName, "application");
      }

      new ProjectGraph(rootId, new ArrayList<>(nodes.values()), edges).write(graphPath);
    } catch (Exception e) {
      logger.warn("Could not write JVM Hotpath project graph: {}", e.getMessage());
    }
  }

  private Configuration findGraphConfiguration(Project project, List<String> names) {
    for (String name : names) {
      Configuration configuration = project.getConfigurations().findByName(name);
      if (configuration != null) return configuration;
    }
    return null;
  }

  private static void walkProjectGraph(
      ResolvedComponentResult component,
      String rootId,
      String rootDirectoryName,
      Map<String, String> projectDirectoryNames,
      Map<String, ProjectGraph.Node> nodes,
      List<ProjectGraph.Edge> edges,
      Set<String> edgeKeys,
      Set<String> visited) {
    String componentId = component.getId().getDisplayName();
    if (!visited.add(componentId)) return;
    addProjectNode(
        nodes,
        componentId,
        rootId,
        rootDirectoryName,
        componentId.equals(rootId) ? "application" : "dependency");

    for (DependencyResult result : component.getDependencies()) {
      if (!(result instanceof ResolvedDependencyResult)) continue;
      ResolvedComponentResult selected = ((ResolvedDependencyResult) result).getSelected();
      ComponentIdentifier selectedIdentifier = selected.getId();
      String selectedId = selectedIdentifier.getDisplayName();
      addProjectNode(
          nodes,
          selectedIdentifier,
          rootId,
          rootDirectoryName,
          projectDirectoryNames,
          "dependency");
      String edgeKey = componentId + "\n" + selectedId;
      if (edgeKeys.add(edgeKey)) edges.add(new ProjectGraph.Edge(componentId, selectedId));
      walkProjectGraph(
          selected,
          rootId,
          rootDirectoryName,
          projectDirectoryNames,
          nodes,
          edges,
          edgeKeys,
          visited);
    }
  }

  private static void addProjectNode(
      Map<String, ProjectGraph.Node> nodes,
      String id,
      String rootId,
      String rootDirectoryName,
      String role) {
    String label = id;
    String name = id;
    if (id.equals(rootId)) {
      label = rootDirectoryName;
      name = label;
    } else if (id.startsWith("project ")) {
      String path = id.substring("project ".length()).trim();
      int colon = path.lastIndexOf(':');
      label = colon >= 0 ? path.substring(colon + 1) : path;
      if (label.isEmpty()) label = path;
      name = label;
    } else if (id.startsWith("module ")) {
      String coordinates = id.substring("module ".length()).trim();
      String[] parts = coordinates.split(":");
      label = parts.length > 1 ? parts[1] : coordinates;
      name = coordinates;
    }
    nodes.putIfAbsent(id, new ProjectGraph.Node(id, label, name, role));
  }

  private static void addProjectNode(
      Map<String, ProjectGraph.Node> nodes,
      ComponentIdentifier identifier,
      String rootId,
      String rootDirectoryName,
      Map<String, String> projectDirectoryNames,
      String role) {
    String id = identifier.getDisplayName();
    String label;
    String name;
    if (identifier instanceof ModuleComponentIdentifier) {
      ModuleComponentIdentifier module = (ModuleComponentIdentifier) identifier;
      label = module.getModule();
      name = module.getGroup() + ":" + module.getModule() + ":" + module.getVersion();
    } else if (identifier instanceof ProjectComponentIdentifier) {
      ProjectComponentIdentifier dependencyProject = (ProjectComponentIdentifier) identifier;
      String directoryName = projectDirectoryNames.get(dependencyProject.getProjectPath());
      label = directoryName == null ? dependencyProject.getProjectName() : directoryName;
      name = label;
    } else {
      label = id;
      name = id;
    }
    if (id.equals(rootId)) {
      label = rootDirectoryName;
      name = label;
    }
    nodes.putIfAbsent(id, new ProjectGraph.Node(id, label, name, role));
  }

  private File resolveOutputFile(Project project, JvmHotpathExtension extension) {
    String configured = extension.getOutput().getOrElse("");
    if (!configured.isEmpty()) return new File(configured);
    return project
        .getLayout()
        .getBuildDirectory()
        .dir("site/jvm-hotpath")
        .get()
        .file("execution-report.html")
        .getAsFile();
  }

  private String buildPackages(Project project, JvmHotpathExtension extension) {
    Set<String> packageList = new LinkedHashSet<>();

    if (project.getGroup() != null && !project.getGroup().toString().isEmpty()) {
      packageList.add(project.getGroup().toString());
    }

    String extPackages = extension.getPackages().get();
    if (extPackages != null && !extPackages.isEmpty()) {
      for (String p : extPackages.split(",")) {
        String trimmed = p.trim();
        if (!trimmed.isEmpty()) {
          packageList.add(trimmed);
        }
      }
    }

    return String.join(",", packageList);
  }

  private String collectSourcePaths(Project project, JvmHotpathExtension extension) {
    Set<String> sourcePaths = new LinkedHashSet<>();

    for (Project p : project.getAllprojects()) {
      String buildDirPath = p.getLayout().getBuildDirectory().getAsFile().get().getAbsolutePath();
      p.getPlugins()
          .withType(
              JavaPlugin.class,
              javaPlugin -> {
                SourceSet mainSourceSet =
                    p.getExtensions()
                        .findByType(JavaPluginExtension.class)
                        .getSourceSets()
                        .findByName("main");
                if (mainSourceSet != null) {
                  mainSourceSet
                      .getAllJava()
                      .getSrcDirs()
                      .forEach(dir -> {
                        if (dir.exists() && !dir.getAbsolutePath().startsWith(buildDirPath)) {
                          sourcePaths.add(dir.getAbsolutePath());
                        }
                      });
                }
              });
    }

    String extSourcepath = extension.getSourcepath().get();
    if (extSourcepath != null && !extSourcepath.isEmpty()) {
      String separator = System.getProperty("path.separator");
      for (String s : extSourcepath.split(separator)) {
        String trimmed = s.trim();
        if (!trimmed.isEmpty()) {
          sourcePaths.add(trimmed);
        }
      }
    }

    return String.join(System.getProperty("path.separator"), sourcePaths);
  }

  /**
   * When JMH is present, resolves its runtime classpath to find the bundled ASM version and warns
   * if it is too old to instrument the current JVM's class file format. JMH ships its own ASM copy;
   * if it is older than what the running JDK requires, the agent will throw "Unsupported class file
   * major version" inside benchmark forks.
   *
   * <p>ASM 9.x support matrix: minor version N supports up to Java (16 + N). e.g. ASM 9.0 → Java
   * 16, ASM 9.1 → Java 17, ASM 9.5 → Java 21.
   */
  private void warnIfJmhAsmIncompatible(Project project) {
    if (!project.getPlugins().hasPlugin("me.champeau.jmh")) {
      return;
    }

    Configuration jmhRuntime = project.getConfigurations().findByName("jmhRuntimeClasspath");
    if (jmhRuntime == null) {
      return;
    }

    try {
      for (File f : jmhRuntime) {
        String name = f.getName();
        // Match core ASM jar only: asm-9.0.jar, asm-9.9.1.jar — not asm-tree-*, asm-commons-*, etc.
        if (!name.matches("asm-\\d.*\\.jar")) {
          continue;
        }

        // Strip "asm-" prefix and ".jar" suffix to get the version string
        String version = name.substring(4, name.length() - 4);
        String[] parts = version.split("\\.");
        if (parts.length < 2) {
          return;
        }

        int currentJava = Integer.parseInt(JavaVersion.current().getMajorVersion());
        int maxJava = maxJavaSupportedByAsm(version);

        if (maxJava >= 0 && currentJava > maxJava) {
          project
              .getLogger()
              .warn(
                  "[jvm-hotpath] JMH is using ASM {} (supports up to Java {}) but you are running"
                      + " Java {}. The jvm-hotpath agent will throw 'Unsupported class file major"
                      + " version' inside JMH benchmark forks. Force ASM 9.{}+ in your jmh"
                      + " dependencies — see https://github.com/sfkamath/jvm-hotpath#jmh-integration",
                  version,
                  maxJava,
                  currentJava,
                  currentJava - 16);
        }
        return; // only need the core ASM jar
      }
    } catch (Exception e) {
      project
          .getLogger()
          .debug("[jvm-hotpath] Could not check JMH ASM compatibility: {}", e.getMessage());
    }
  }

  /**
   * Returns the maximum Java version supported by the given ASM version string, or -1 if the
   * version cannot be parsed. ASM 9.x supports Java (16 + minor): e.g. 9.0 → 16, 9.1 → 17. Pre-9.x
   * ASM is treated as supporting at most Java 15.
   */
  static int maxJavaSupportedByAsm(String asmVersion) {
    String[] parts = asmVersion.split("\\.");
    if (parts.length < 2) {
      return -1;
    }
    try {
      int major = Integer.parseInt(parts[0]);
      int minor = Integer.parseInt(parts[1]);
      if (major == 9) {
        return 16 + minor;
      }
      return major < 9 ? 15 : Integer.MAX_VALUE;
    } catch (NumberFormatException e) {
      return -1;
    }
  }

  private String loadPluginVersion() {
    Properties props = new Properties();
    try (InputStream is = getClass().getResourceAsStream("/jvm-hotpath-plugin.properties")) {
      if (is != null) {
        props.load(is);
        return props.getProperty("version", "+");
      }
    } catch (IOException e) {
      // fall through
    }
    return "+";
  }

  private void configureTestTasks(Project project, String agentArg, Action<Task> graphWriter) {
    project
        .getTasks()
        .withType(Test.class)
        .configureEach(test -> {
          test.doFirst(graphWriter);
          test.jvmArgs(agentArg);
        });
  }

  private void configureJavaExecTasks(Project project, String agentArg, Action<Task> graphWriter) {
    project
        .getTasks()
        .matching(task -> {
          String taskName = task.getName().toLowerCase();
          return "run".equals(taskName)
              || "bootrun".equals(taskName)
              || "applicationrun".equals(taskName)
              || task.getExtensions().findByType(JavaForkOptions.class) != null;
        })
        .configureEach(task -> {
          if (task instanceof JavaForkOptions) {
            task.doFirst(graphWriter);
            ((JavaForkOptions) task).jvmArgs(agentArg);
          }
        });
  }
}
