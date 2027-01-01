package io.github.sfkamath.jvmhotpath.maven;

import io.github.sfkamath.jvmhotpath.AgentHelp;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.descriptor.PluginDescriptor;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;

/**
 * Prints every user-settable parameter of the plugin's goals with its description, property and
 * default, then the agent options. Both come from their declarations: the {@code @Parameter} fields
 * and javadoc via the generated plugin descriptor, and {@code HotpathOption}.
 */
@Mojo(name = "help", requiresProject = false)
public class HelpMojo extends AbstractMojo {

  @Parameter(defaultValue = "${plugin}", readonly = true)
  private PluginDescriptor plugin;

  @Override
  public void execute() {
    getLog().info("\n" + PluginHelp.describe(plugin) + "\n" + AgentHelp.agentOnlyText());
  }
}
