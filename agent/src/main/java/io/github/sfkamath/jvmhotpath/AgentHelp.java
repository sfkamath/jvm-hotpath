package io.github.sfkamath.jvmhotpath;

import io.github.sfkamath.jvmhotpath.HotpathOption.Scope;

/** The agent's option reference, generated from {@link HotpathOption} for the agent and plugins. */
public final class AgentHelp {

  private static final int COLUMN = column();

  private AgentHelp() {}

  /** Returns the full reference: every option is optional, grouped by where it can be set. */
  public static String text() {
    return "JVM Hotpath agent options (all optional)\n\n"
        + "Usage: -javaagent:jvm-hotpath-agent.jar=<option>=<value>[,<option>=<value>...]\n"
        + "       -javaagent:jvm-hotpath-agent.jar=help      prints this text and exits 0\n\n"
        + group("Agent-only options", Scope.AGENT_ONLY)
        + group("Options shared with the Maven and Gradle plugins", Scope.SHARED);
  }

  /**
   * Returns only the options the build plugins cannot set; the plugins list the rest themselves.
   */
  public static String agentOnlyText() {
    return group(
        "Agent-only options (pass on the -javaagent: argument, not through the plugin)",
        Scope.AGENT_ONLY);
  }

  /** Whether the agent argument string asks for help rather than configuring a run. */
  public static boolean isRequested(String agentArgs) {
    return agentArgs != null && agentArgs.trim().equalsIgnoreCase("help");
  }

  /**
   * Returns an option's description followed by its default. For the agent that is the agent's
   * default plus what the plugins assume instead; for a plugin it is the plugin's effective one.
   */
  public static String describe(HotpathOption option, boolean forPlugin) {
    String described = option.description() + "\nDefault: ";
    if (forPlugin) {
      return described + option.effectivePluginDefault();
    }
    return described
        + option.defaultValue()
        + option.pluginDefault().map(d -> "; via the plugins: " + d).orElse("");
  }

  /** Width of the name column: the longest {@code key=hint} plus two spaces. */
  static int column() {
    int longest = 0;
    for (HotpathOption option : HotpathOption.values()) {
      longest = Math.max(longest, (option.key() + "=" + option.valueHint()).length());
    }
    return longest + 2;
  }

  private static String group(String heading, Scope scope) {
    String indent = " ".repeat(COLUMN);
    StringBuilder text = new StringBuilder(heading).append(":\n");
    for (HotpathOption option : HotpathOption.values()) {
      if (option.scope() != scope) {
        continue;
      }
      text.append(String.format("%-" + COLUMN + "s", option.key() + "=" + option.valueHint()))
          .append(describe(option, false).replace("\n", "\n" + indent))
          .append('\n');
    }
    return text.append('\n').toString();
  }
}
