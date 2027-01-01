package io.github.sfkamath.jvmhotpath.maven;

import io.github.sfkamath.jvmhotpath.HotpathOption;
import io.github.sfkamath.jvmhotpath.ProjectGraph;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.apache.maven.artifact.Artifact;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.model.Dependency;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugins.annotations.Component;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;
import org.apache.maven.project.MavenProject;
import org.eclipse.aether.RepositorySystem;
import org.eclipse.aether.RepositorySystemSession;
import org.eclipse.aether.artifact.DefaultArtifact;
import org.eclipse.aether.repository.RemoteRepository;
import org.eclipse.aether.resolution.ArtifactRequest;
import org.eclipse.aether.resolution.ArtifactResult;

@Mojo(
    name = "prepare-agent",
    defaultPhase = LifecyclePhase.INITIALIZE,
    requiresDependencyResolution = ResolutionScope.TEST)
public class PrepareAgentMojo extends AbstractMojo {

  @Parameter(defaultValue = "${project}", readonly = true)
  private MavenProject project;

  @Parameter(defaultValue = "${plugin.artifacts}", readonly = true)
  private List<Artifact> pluginArtifacts;

  @Component private RepositorySystem repoSystem;

  @Parameter(defaultValue = "${repositorySystemSession}", readonly = true)
  private RepositorySystemSession repoSession;

  @Parameter(defaultValue = "${project.remoteProjectRepositories}", readonly = true)
  private List<RemoteRepository> remoteRepos;

  @Parameter(defaultValue = "${session}", readonly = true)
  private MavenSession session;

  /** See {@link HotpathOption#PACKAGES}. */
  @Parameter(property = "jvm-hotpath.packages")
  private String packages;

  /** See {@link HotpathOption#EXCLUDE}. */
  @Parameter(property = "jvm-hotpath.exclude")
  private String exclude;

  /** See {@link HotpathOption#EXCLUSIONS}. */
  @Parameter(property = "jvm-hotpath.exclusions")
  private File exclusions;

  /** See {@link HotpathOption#FLUSH_INTERVAL}. */
  @Parameter(property = "jvm-hotpath.flushInterval", defaultValue = "0")
  private int flushInterval;

  /** See {@link HotpathOption#OUTPUT}. */
  @Parameter(
      property = "jvm-hotpath.output",
      defaultValue = "${project.build.directory}/site/jvm-hotpath/execution-report.html")
  private File output;

  /** See {@link HotpathOption#SOURCEPATH}. */
  @Parameter(property = "jvm-hotpath.sourcepath")
  private String sourcepath;

  /** See {@link HotpathOption#VERBOSE}. */
  @Parameter(property = "jvm-hotpath.verbose", defaultValue = "false")
  private boolean verbose;

  /** See {@link HotpathOption#KEEP_ALIVE}. */
  @Parameter(property = "jvm-hotpath.keepAlive", defaultValue = "false")
  private boolean keepAlive;

  /** See {@link HotpathOption#HTML}. */
  @Parameter(property = "jvm-hotpath.html", defaultValue = "true")
  private boolean html;

  /** See {@link HotpathOption#PORT}. */
  @Parameter(property = "jvm-hotpath.port", defaultValue = "-1")
  private int port;

  /** See {@link HotpathOption#APPEND}. */
  @Parameter(property = "jvm-hotpath.append", defaultValue = "false")
  private boolean append;

  /** See {@link HotpathOption#DELTAS_ONLY}. */
  @Parameter(property = "jvm-hotpath.deltasOnly", defaultValue = "false")
  private boolean deltasOnly;

  /** See {@link HotpathOption#PROPERTY_NAME}. */
  @Parameter(property = "jvm-hotpath.propertyName", defaultValue = "argLine")
  private String propertyName;

  /** See {@link HotpathOption#MAIN_CLASS}. */
  @Parameter(property = "jvm-hotpath.mainClass")
  private String mainClass;

  /** See {@link HotpathOption#INSTRUMENT_DURING_TESTS}. */
  @Parameter(property = "jvm-hotpath.instrumentDuringTests", defaultValue = "false")
  private boolean instrumentDuringTests;

  /**
   * Old name of {@code instrumentDuringTests}, still read with a warning.
   *
   * @deprecated use {@code instrumentDuringTests}
   */
  @Deprecated
  @Parameter(property = "jvm-hotpath.instrumentTests")
  private Boolean instrumentTests;

  /** See {@link HotpathOption#SKIP}. */
  @Parameter(property = "jvm-hotpath.skip", defaultValue = "false")
  private boolean skip;

  /** See {@link HotpathOption#INCLUDES}. */
  @Parameter private List<DependencyConfig> includes;

  public static class DependencyConfig {
    @Parameter(required = true)
    String groupId;

    @Parameter(required = true)
    String artifactId;

    @Parameter String version;

    @Parameter String packageName;
  }

  @Override
  public void execute() throws MojoExecutionException {
    if (skip) {
      getLog().info("JVM Hotpath is skipped.");
      return;
    }
    applyDeprecatedNames();

    File agentJar = findAgentJar();
    if (agentJar == null) {
      throw new MojoExecutionException(
          "Could not find jvm-hotpath-agent JAR in plugin dependencies.");
    }

    // --- Calculate Packages ---
    Set<String> packageList = new HashSet<>();
    // 1. Default: Project groupId
    if (project.getGroupId() != null && !project.getGroupId().isEmpty()) {
      packageList.add(project.getGroupId());
    }
    // 2. Add configured packages
    if (packages != null && !packages.isEmpty()) {
      for (String p : packages.split(",", 0)) {
        packageList.add(p.trim());
      }
    }
    // 3. Add packages from includes
    if (includes != null) {
      for (DependencyConfig dep : includes) {
        if (dep.packageName != null && !dep.packageName.isEmpty()) {
          packageList.add(dep.packageName);
        }
      }
    }

    // --- Calculate Source Path ---
    Set<String> sourcePathList = new HashSet<>();
    // 1. Default: Project compile source roots
    List<String> roots = project.getCompileSourceRoots();
    if (roots != null) {
      sourcePathList.addAll(roots);
    }
    // 2. Add configured sourcepath
    if (sourcepath != null && !sourcepath.isEmpty()) {
      for (String s : sourcepath.split(Pattern.quote(File.pathSeparator), 0)) {
        sourcePathList.add(s.trim());
      }
    }
    // 3. Resolve sources for includes
    if (includes != null && !includes.isEmpty()) {
      resolveDependencySources(sourcePathList);
    }

    Path projectGraphPath = writeProjectGraph();

    // --- Build Agent Argument String ---
    StringBuilder args = new StringBuilder();

    String finalPackages = String.join(",", packageList);
    if (!finalPackages.isEmpty()) {
      args.append("packages=").append(finalPackages);
    }

    if (exclude != null && !exclude.isEmpty()) {
      if (args.length() > 0) {
        args.append(",");
      }
      args.append("exclude=").append(exclude);
    }

    if (exclusions != null) {
      if (args.length() > 0) {
        args.append(",");
      }
      args.append("exclusions=").append(exclusions.getAbsolutePath());
    }

    if (flushInterval > 0) {
      if (args.length() > 0) {
        args.append(",");
      }
      args.append("flushInterval=").append(flushInterval);
    }

    if (output != null) {
      if (args.length() > 0) {
        args.append(",");
      }
      args.append("output=").append(output.getAbsolutePath());
    }

    String finalSourcepath = String.join(File.pathSeparator, sourcePathList);
    if (!finalSourcepath.isEmpty()) {
      if (args.length() > 0) {
        args.append(",");
      }
      args.append("sourcepath=").append(finalSourcepath);
    }

    if (projectGraphPath != null) {
      if (args.length() > 0) {
        args.append(",");
      }
      args.append("projectGraph=").append(projectGraphPath);
    }

    if (verbose) {
      if (args.length() > 0) {
        args.append(",");
      }
      args.append("verbose=true");
    }

    if (keepAlive) {
      if (args.length() > 0) {
        args.append(",");
      }
      args.append("keepAlive=true");
    }

    if (!html) {
      if (args.length() > 0) {
        args.append(",");
      }
      args.append("html=false");
    }

    if (port >= 0) {
      if (args.length() > 0) {
        args.append(",");
      }
      args.append("port=").append(port);
    }

    if (append) {
      if (args.length() > 0) {
        args.append(",");
      }
      args.append("append=true");
    }

    if (deltasOnly) {
      if (args.length() > 0) {
        args.append(",");
      }
      args.append("deltasOnly=true");
    }

    String agentString = "-javaagent:" + agentJar.getAbsolutePath();
    if (args.length() > 0) {
      agentString += "=" + args.toString();
    }
    String effectivePropertyName = resolvePropertyName();
    if ("argLine".equals(effectivePropertyName)
        && agentString.chars().anyMatch(Character::isWhitespace)) {
      agentString = "\"" + agentString + "\"";
    }

    // --- Set Property ---
    String existing = project.getProperties().getProperty(effectivePropertyName);
    if (existing != null && !existing.isEmpty()) {
      agentString = agentString + " " + existing;
    }

    project.getProperties().setProperty(effectivePropertyName, agentString);
    warnIfJmhAsmIncompatible();
    populateExecMainClass();
    validateExecMainClassIfNeeded();
    getLog().info("JVM Hotpath configured.");
    getLog().info("Agent String: " + agentString);
    if (verbose) {
      getLog().info("Packages: " + finalPackages);
      getLog().info("Sourcepath: " + finalSourcepath);
    }
    getLog().debug("Set " + effectivePropertyName + " to: " + agentString);
  }

  /** Folds the deprecated {@code instrumentTests} into {@code instrumentDuringTests}, warning. */
  private void applyDeprecatedNames() {
    if (instrumentTests != null) {
      getLog().warn("jvm-hotpath: instrumentTests is deprecated; use instrumentDuringTests.");
      instrumentDuringTests |= instrumentTests;
    }
  }

  private String resolvePropertyName() {
    if (propertyName == null || propertyName.trim().isEmpty()) {
      return "argLine";
    }
    if (!instrumentDuringTests && "argLine".equals(propertyName)) {
      return "jvmHotpathAgentArg";
    }
    return propertyName;
  }

  private void populateExecMainClass() {
    String existingExecMainClass =
        firstNonBlank(readProperty("exec.mainClass"), System.getProperty("exec.mainClass"));
    if (existingExecMainClass != null) {
      project.getProperties().setProperty("exec.mainClass", existingExecMainClass);
      return;
    }

    String inferredMainClass =
        firstNonBlank(
            resolveMainClassHint(),
            readProperty("main.class"),
            readProperty("mainClass"),
            readProperty("start-class"),
            readProperty("spring-boot.run.main-class"));

    if (inferredMainClass != null) {
      project.getProperties().setProperty("exec.mainClass", inferredMainClass);
      getLog().info("Inferred exec.mainClass: " + inferredMainClass);
    } else {
      getLog()
          .debug(
              "No main class inferred. Set -Dexec.mainClass=... or define one of: "
                  + "jvm-hotpath.mainClass, main.class, mainClass, start-class.");
    }
  }

  private void validateExecMainClassIfNeeded() throws MojoExecutionException {
    if (!isExecGoalRequested()) {
      return;
    }

    String execMainClass =
        firstNonBlank(readProperty("exec.mainClass"), System.getProperty("exec.mainClass"));
    if (execMainClass != null) {
      return;
    }

    throw new MojoExecutionException(
        "Could not determine exec.mainClass for exec:exec. Set one of: "
            + "-Dexec.mainClass=..., -Djvm-hotpath.mainClass=..., or <mainClass> in "
            + "jvm-hotpath-maven-plugin configuration.");
  }

  private boolean isExecGoalRequested() {
    if (session == null || session.getGoals() == null) {
      return false;
    }

    for (String goal : session.getGoals()) {
      if (goal == null) {
        continue;
      }
      String normalized = goal.trim().toLowerCase(Locale.ROOT);
      if (normalized.isEmpty()) {
        continue;
      }
      if ("exec:exec".equals(normalized)) {
        return true;
      }
      if (normalized.endsWith(":exec")
          && (normalized.startsWith("exec:") || normalized.contains("exec-maven-plugin"))) {
        return true;
      }
    }
    return false;
  }

  private String resolveMainClassHint() {
    if (session != null
        && session.getUserProperties() != null
        && session.getUserProperties().containsKey("jvm-hotpath.mainClass")) {
      String raw = session.getUserProperties().getProperty("jvm-hotpath.mainClass");
      return raw == null ? "" : raw.trim();
    }
    return mainClass;
  }

  private String readProperty(String key) {
    if (key == null || key.trim().isEmpty()) {
      return null;
    }

    String fromUser =
        session == null || session.getUserProperties() == null
            ? null
            : session.getUserProperties().getProperty(key);
    String fromProject =
        project == null || project.getProperties() == null
            ? null
            : project.getProperties().getProperty(key);
    String fromSystem = System.getProperty(key);

    return firstNonBlank(fromUser, fromProject, fromSystem);
  }

  private String firstNonBlank(String... candidates) {
    if (candidates == null) {
      return null;
    }
    for (String candidate : candidates) {
      if (candidate != null && !candidate.trim().isEmpty()) {
        return candidate.trim();
      }
    }
    return null;
  }

  private void resolveDependencySources(Set<String> sourcePathList) {
    for (DependencyConfig dep : includes) {
      String version = dep.version;

      // If version is missing, try to find it in the project's artifacts
      if (version == null || version.isEmpty()) {
        for (Artifact a : project.getArtifacts()) {
          if (a.getGroupId().equals(dep.groupId) && a.getArtifactId().equals(dep.artifactId)) {
            version = a.getVersion();
            break;
          }
        }
      }

      if (version == null) {
        getLog()
            .warn(
                "Could not determine version for included dependency: "
                    + dep.groupId
                    + ":"
                    + dep.artifactId);
        continue;
      }

      try {
        // Request the sources jar
        org.eclipse.aether.artifact.Artifact requestArtifact =
            new DefaultArtifact(dep.groupId, dep.artifactId, "sources", "jar", version);

        ArtifactRequest request = new ArtifactRequest();
        request.setArtifact(requestArtifact);
        request.setRepositories(remoteRepos);

        getLog().debug("Resolving sources for: " + requestArtifact);
        ArtifactResult result = repoSystem.resolveArtifact(repoSession, request);

        if (result.isResolved()) {
          File sourceJar = result.getArtifact().getFile();
          if (sourceJar != null) {
            sourcePathList.add(sourceJar.getAbsolutePath());
            getLog().info("Included sources: " + sourceJar.getName());
          }
        }
      } catch (Exception e) {
        getLog()
            .warn(
                "Failed to resolve sources for "
                    + dep.groupId
                    + ":"
                    + dep.artifactId
                    + " ("
                    + e.getMessage()
                    + ")");
      }
    }
  }

  private Path writeProjectGraph() {
    String rootId = coordinate(project.getGroupId(), project.getArtifactId(), project.getVersion());
    Map<String, ProjectGraph.Node> nodes = new LinkedHashMap<>();
    Map<String, String> aliases = new LinkedHashMap<>();
    Map<String, String> groupArtifactIds = new LinkedHashMap<>();
    Set<String> edgeKeys = new LinkedHashSet<>();
    List<ProjectGraph.Edge> edges = new ArrayList<>();

    addNode(nodes, rootId, project.getBasedir().getName(), project.getArtifactId(), "application");
    addAlias(aliases, groupArtifactIds, project.getGroupId(), project.getArtifactId(), rootId);

    for (Artifact artifact : project.getArtifacts()) {
      String id =
          coordinate(artifact.getGroupId(), artifact.getArtifactId(), artifact.getVersion());
      addNode(nodes, id, projectLabel(artifact), artifact.getArtifactId(), "dependency");
      addAlias(aliases, groupArtifactIds, artifact.getGroupId(), artifact.getArtifactId(), id);
      addAlias(aliases, artifact.getDependencyConflictId(), id);
      addAlias(aliases, artifact.toString(), id);
      addAlias(
          aliases,
          artifact.getGroupId() + ":" + artifact.getArtifactId() + ":" + artifact.getVersion(),
          id);
    }

    // Maven's resolved artifacts retain their dependency trails. Reconstruct each trail as edges
    // rather than flattening the dependency set, which preserves the graph the build resolved.
    for (Artifact artifact : project.getArtifacts()) {
      String artifactId =
          coordinate(artifact.getGroupId(), artifact.getArtifactId(), artifact.getVersion());
      String previous = null;
      List<String> dependencyTrail = artifact.getDependencyTrail();
      if (dependencyTrail == null) continue;
      for (String raw : dependencyTrail) {
        String current = resolveAlias(raw, aliases, groupArtifactIds);
        if (current == null) continue;
        if (previous != null && !previous.equals(current)) {
          addEdge(edges, edgeKeys, previous, current);
        }
        previous = current;
      }
      if (previous != null && !previous.equals(artifactId)) {
        addEdge(edges, edgeKeys, previous, artifactId);
      }
    }

    // Direct dependencies are authoritative even when Maven omits a trail entry for a conflict.
    for (Dependency dependency : project.getDependencies()) {
      String child =
          groupArtifactIds.get(dependency.getGroupId() + ":" + dependency.getArtifactId());
      if (child != null && !child.equals(rootId)) {
        addEdge(edges, edgeKeys, rootId, child);
      }
    }

    ProjectGraph graph = new ProjectGraph(rootId, new ArrayList<>(nodes.values()), edges);
    try {
      Path outputPath = output.toPath().toAbsolutePath().normalize();
      Path parent = outputPath.getParent();
      if (parent == null) parent = Path.of(".");
      Path graphPath = parent.resolve("execution-project-graph.json");
      Files.deleteIfExists(graphPath);
      graph.write(graphPath);
      return graphPath;
    } catch (Exception e) {
      getLog().warn("Could not write JVM Hotpath project graph: " + e.getMessage());
      return null;
    }
  }

  private static ProjectGraph.Node addNode(
      Map<String, ProjectGraph.Node> nodes,
      String id,
      String projectName,
      String name,
      String role) {
    return nodes.computeIfAbsent(id, key -> new ProjectGraph.Node(id, projectName, name, role));
  }

  private static void addAlias(
      Map<String, String> aliases,
      Map<String, String> groupArtifactIds,
      String groupId,
      String artifactId,
      String id) {
    if (groupId != null && artifactId != null) {
      groupArtifactIds.putIfAbsent(groupId + ":" + artifactId, id);
      addAlias(aliases, groupId + ":" + artifactId, id);
    }
  }

  private static void addAlias(Map<String, String> aliases, String alias, String id) {
    if (alias != null && !alias.isBlank()) aliases.putIfAbsent(alias, id);
  }

  private static String resolveAlias(
      String raw, Map<String, String> aliases, Map<String, String> groupArtifactIds) {
    if (raw == null) return null;
    String exact = aliases.get(raw);
    if (exact != null) return exact;
    String[] parts = raw.split(":", 0);
    if (parts.length >= 2) return groupArtifactIds.get(parts[0] + ":" + parts[1]);
    return null;
  }

  private static void addEdge(
      List<ProjectGraph.Edge> edges, Set<String> edgeKeys, String from, String to) {
    String key = from + "\n" + to;
    if (edgeKeys.add(key)) edges.add(new ProjectGraph.Edge(from, to));
  }

  private String projectLabel(Artifact artifact) {
    if (session != null && session.getProjects() != null) {
      for (MavenProject reactorProject : session.getProjects()) {
        if (artifact.getGroupId().equals(reactorProject.getGroupId())
            && artifact.getArtifactId().equals(reactorProject.getArtifactId())
            && reactorProject.getBasedir() != null) {
          return reactorProject.getBasedir().getName();
        }
      }
    }
    return artifact.getArtifactId();
  }

  private static String coordinate(String groupId, String artifactId, String version) {
    return String.valueOf(groupId)
        + ":"
        + String.valueOf(artifactId)
        + ":"
        + String.valueOf(version);
  }

  /**
   * Checks whether JMH is on the project's classpath and, if so, whether its bundled ASM version is
   * too old for the running JVM. JMH ships its own ASM copy; if it predates support for the current
   * Java class file format, the agent will throw "Unsupported class file major version" inside
   * benchmark forks.
   */
  private void warnIfJmhAsmIncompatible() {
    boolean hasJmh = false;
    String asmVersion = null;

    for (Artifact artifact : project.getArtifacts()) {
      if ("org.openjdk.jmh".equals(artifact.getGroupId())
          && "jmh-core".equals(artifact.getArtifactId())) {
        hasJmh = true;
      }
      if ("org.ow2.asm".equals(artifact.getGroupId()) && "asm".equals(artifact.getArtifactId())) {
        asmVersion = artifact.getVersion();
      }
    }

    if (!hasJmh || asmVersion == null) {
      return;
    }

    int maxJava = maxJavaSupportedByAsm(asmVersion);
    int currentJava = Runtime.version().feature();

    if (maxJava >= 0 && currentJava > maxJava) {
      getLog()
          .warn(
              "[jvm-hotpath] JMH is using ASM "
                  + asmVersion
                  + " (supports up to Java "
                  + maxJava
                  + ") but you are running Java "
                  + currentJava
                  + ". The jvm-hotpath agent will throw"
                  + " 'Unsupported class file major version' inside JMH benchmark forks."
                  + " Add ASM 9."
                  + (currentJava - 16)
                  + "+ to your jmh dependencies"
                  + " — see https://github.com/sfkamath/jvm-hotpath#jmh-integration");
    }
  }

  /**
   * Returns the maximum Java version supported by the given ASM version, or -1 if unparseable. ASM
   * 9.x supports Java (16 + minor): e.g. 9.0 → 16, 9.1 → 17, 9.5 → 21. Pre-9.x ASM supports at most
   * Java 15.
   */
  static int maxJavaSupportedByAsm(String asmVersion) {
    String[] parts = asmVersion.split("\\.", 0);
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

  private File findAgentJar() {
    for (Artifact artifact : pluginArtifacts) {
      if ("jvm-hotpath-agent".equals(artifact.getArtifactId())
          && "io.github.sfkamath".equals(artifact.getGroupId())) {
        return artifact.getFile();
      }
    }
    return null;
  }
}
