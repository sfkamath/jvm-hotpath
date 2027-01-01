package io.github.sfkamath.jvmhotpath.maven;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.sfkamath.jvmhotpath.HotpathOption;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import org.apache.maven.plugin.descriptor.MojoDescriptor;
import org.apache.maven.plugin.descriptor.Parameter;
import org.apache.maven.plugin.descriptor.PluginDescriptor;
import org.apache.maven.plugin.descriptor.PluginDescriptorBuilder;
import org.codehaus.plexus.configuration.PlexusConfiguration;
import org.junit.jupiter.api.Test;

class PluginHelpTest {

  private static PluginDescriptor descriptor() throws Exception {
    try (InputStream in = PluginHelpTest.class.getResourceAsStream("/META-INF/maven/plugin.xml");
        Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
      return new PluginDescriptorBuilder().build(reader);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String described() throws Exception {
    return PluginHelp.describe(descriptor());
  }

  @Test
  void everySettableParameterIsDeclaredInTheOptionEnum() throws Exception {
    for (MojoDescriptor mojo : descriptor().getMojos()) {
      for (Parameter parameter : mojo.getParameters()) {
        if (parameter.isEditable() && parameter.getDeprecated() == null) {
          assertTrue(
              HotpathOption.of(parameter.getName()).isPresent(),
              mojo.getGoal() + " parameter " + parameter.getName() + " is not in HotpathOption");
        }
      }
    }
  }

  @Test
  void parameterDefaultsAgreeWithTheDeclaredPluginDefaults() throws Exception {
    for (MojoDescriptor mojo : descriptor().getMojos()) {
      for (Parameter parameter : mojo.getParameters()) {
        PlexusConfiguration entry =
            mojo.getMojoConfiguration().getChild(parameter.getName(), false);
        String declared = entry == null ? null : entry.getAttribute("default-value");
        if (parameter.isEditable()
            && parameter.getDeprecated() == null
            && declared != null
            && !declared.startsWith("${")) {
          HotpathOption option = HotpathOption.of(parameter.getName()).orElseThrow();
          assertEquals(option.effectivePluginDefault(), declared, parameter.getName());
        }
      }
    }
  }

  @Test
  void helpListsEachSettableParameterWithPropertyDescriptionAndDefault() throws Exception {
    String text = described();
    assertTrue(text.contains("flushInterval  -Djvm-hotpath.flushInterval=<value>"), text);
    assertTrue(text.contains("Regenerate the report every N seconds."), text);
    assertTrue(text.contains("Default: 0"), text);
    assertTrue(text.contains("Also attach the agent while the tests run"), text);
    assertTrue(text.contains("exclusions  -Djvm-hotpath.exclusions=<value>"), text);
    assertTrue(text.contains("skip  -Djvm-hotpath.skip=<value>"), text);
    assertTrue(text.contains("Skip the plugin entirely"), text);
  }

  @Test
  void helpSplitsRequiredFromOptionalAndHidesInternals() throws Exception {
    String text = described();
    assertTrue(text.contains("Required:\n(none)"), text);
    assertTrue(
        text.indexOf("plugin-only:") > text.indexOf("passed to the agent")
            && text.indexOf("mainClass") > text.indexOf("plugin-only:")
            && text.indexOf("flushInterval") < text.indexOf("plugin-only:"),
        text);
    assertFalse(text.contains("pluginArtifacts"), text);
    assertFalse(text.contains("jvm-hotpath:help"), text);
  }
}
