package io.github.sfkamath.jvmhotpath;

import java.util.List;
import java.util.Set;

/**
 * Decides whether a class is in scope for hotpath measurement.
 *
 * <p>Shared by {@link ExecutionCountTransformer} (which instruments loaded classes) and {@link
 * ClassFileInventoryScanner} (which builds the coverage denominator from classfiles on disk). Both
 * must agree exactly: a class counted in the denominator but never instrumented would read as
 * permanently unexecuted, and a class instrumented but absent from the denominator would push
 * coverage above 100%.
 */
final class InstrumentationFilter {

  /**
   * Agent-internal classes; instrumenting these would recurse through the counter store.
   *
   * <p>Agent classes are excluded by package or class prefixes. Application samples can share the
   * root package, so the dynamic discovery test checks that every shipped agent class is covered.
   */
  private static final String[] AGENT_PREFIXES = {
    "io/github/sfkamath/jvmhotpath/jsonb/",
    "io/github/sfkamath/jvmhotpath/report/",
    "io/github/sfkamath/jvmhotpath/server/",
    "io/github/sfkamath/jvmhotpath/shaded/",
    "io/github/sfkamath/jvmhotpath/AgentHelp",
    "io/github/sfkamath/jvmhotpath/ClassFileInventory",
    "io/github/sfkamath/jvmhotpath/ClassPathEntries",
    "io/github/sfkamath/jvmhotpath/Concurrency",
    "io/github/sfkamath/jvmhotpath/Execution",
    "io/github/sfkamath/jvmhotpath/FlushExecutor",
    "io/github/sfkamath/jvmhotpath/Hotpath",
    "io/github/sfkamath/jvmhotpath/KeepAliveHandle",
    "io/github/sfkamath/jvmhotpath/Instrumentation",
    "io/github/sfkamath/jvmhotpath/ProjectGraph",
    "io/github/sfkamath/jvmhotpath/Report",
    "io/github/sfkamath/jvmhotpath/Source"
  };

  /**
   * Framework-generated classes that have no source file to map back to; see {@link
   * InstrumentationExclusions}.
   */
  private static volatile List<String> generatedMarkers =
      InstrumentationExclusions.generatedMarkers(null);

  /** Replaces the generated-class markers, as the agent does for its {@code exclusions} option. */
  static void setGeneratedMarkers(List<String> markers) {
    generatedMarkers = List.copyOf(markers);
  }

  /**
   * @param className internal (slash-separated) class name, e.g. {@code org/dizitart/no2/Nitrite}
   * @param availableSources source files found on the sourcepath, or empty to skip the check
   */
  static boolean inScope(
      String className,
      Set<String> availableSources,
      List<String> includePackages,
      List<String> excludePackages) {
    if (className == null) {
      return false;
    }

    String baseName = SourceIdentity.topLevelClassName(className);
    if (!availableSources.isEmpty() && !availableSources.contains(baseName + ".java")) {
      return false;
    }

    for (String prefix : AGENT_PREFIXES) {
      if (className.startsWith(prefix)) {
        return false;
      }
    }

    for (String marker : generatedMarkers) {
      if (className.contains(marker)) {
        return false;
      }
    }

    for (String exclude : excludePackages) {
      if (className.startsWith(exclude)) {
        return false;
      }
    }

    if (includePackages.isEmpty()) {
      return true;
    }
    for (String include : includePackages) {
      if (className.startsWith(include)) {
        return true;
      }
    }
    return false;
  }

  private InstrumentationFilter() {}
}
