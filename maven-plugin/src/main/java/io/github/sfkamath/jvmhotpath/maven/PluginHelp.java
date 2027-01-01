package io.github.sfkamath.jvmhotpath.maven;

import io.github.sfkamath.jvmhotpath.AgentHelp;
import io.github.sfkamath.jvmhotpath.HotpathOption;
import io.github.sfkamath.jvmhotpath.HotpathOption.Scope;
import java.util.Optional;
import org.apache.maven.plugin.descriptor.MojoDescriptor;
import org.apache.maven.plugin.descriptor.Parameter;
import org.apache.maven.plugin.descriptor.PluginDescriptor;
import org.codehaus.plexus.configuration.PlexusConfiguration;

/**
 * Renders the plugin's user-settable goal parameters from the generated plugin descriptor, with
 * descriptions and defaults taken from {@code HotpathOption} wherever one is declared.
 */
final class PluginHelp {

  private PluginHelp() {}

  /** Renders the user-settable parameters of every goal except {@code help}. */
  static String describe(PluginDescriptor descriptor) {
    StringBuilder text = new StringBuilder();
    for (MojoDescriptor mojo : descriptor.getMojos()) {
      if ("help".equals(mojo.getGoal())) {
        continue;
      }
      text.append(descriptor.getGoalPrefix())
          .append(':')
          .append(mojo.getGoal())
          .append(" parameters (set with -D<property> or in <configuration>)\n\n");
      appendGroup(text, mojo, "Required", Group.REQUIRED);
      appendGroup(
          text, mojo, "Optional, passed to the agent as the option of the same name", Group.SHARED);
      appendGroup(text, mojo, "Optional, plugin-only", Group.PLUGIN_ONLY);
    }
    return text.toString();
  }

  private enum Group {
    REQUIRED,
    SHARED,
    PLUGIN_ONLY;

    static Group of(Parameter parameter) {
      if (parameter.isRequired()) {
        return REQUIRED;
      }
      return HotpathOption.of(parameter.getName())
              .filter(option -> option.scope() != Scope.PLUGIN_ONLY)
              .isPresent()
          ? SHARED
          : PLUGIN_ONLY;
    }
  }

  private static void appendGroup(
      StringBuilder text, MojoDescriptor mojo, String heading, Group group) {
    PlexusConfiguration configuration = mojo.getMojoConfiguration();
    text.append(heading).append(":\n");
    boolean any = false;
    for (Parameter parameter : mojo.getParameters()) {
      if (!parameter.isEditable()
          || parameter.getDeprecated() != null
          || Group.of(parameter) != group) {
        continue;
      }
      any = true;
      PlexusConfiguration entry = configuration.getChild(parameter.getName(), false);
      String property = entry == null ? null : entry.getValue();
      text.append(parameter.getName());
      if (property != null) {
        text.append("  ").append(property.replace("${", "-D").replace("}", "=<value>"));
      }
      text.append('\n').append(describe(parameter, entry)).append('\n');
    }
    if (!any) {
      text.append("(none)\n");
    }
    text.append('\n');
  }

  /**
   * The declared description and default; the descriptor's own only for an undeclared parameter.
   */
  private static String describe(Parameter parameter, PlexusConfiguration entry) {
    Optional<String> declared =
        HotpathOption.of(parameter.getName()).map(option -> AgentHelp.describe(option, true));
    if (declared.isPresent()) {
      return "    " + declared.orElseThrow().replace("\n", "\n    ");
    }
    String defaultValue = entry == null ? null : entry.getAttribute("default-value");
    return "    "
        + parameter.getDescription()
        + (defaultValue == null ? "" : "\n    Default: " + defaultValue);
  }
}
