package io.github.sfkamath.jvmhotpath.maven;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.sfkamath.jvmhotpath.HotpathOption;
import io.github.sfkamath.jvmhotpath.HotpathOption.Scope;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.maven.plugin.descriptor.MojoDescriptor;
import org.apache.maven.plugin.descriptor.PluginDescriptor;
import org.apache.maven.plugin.descriptor.PluginDescriptorBuilder;
import org.codehaus.plexus.configuration.PlexusConfiguration;
import org.junit.jupiter.api.Test;

/**
 * The README's options table is rendered from {@link HotpathOption} and the plugin descriptor, so
 * it cannot drift from the code. Stale text fails the build; {@code -Dhotpath.updateReadme=true}
 * rewrites the block between the markers.
 */
class ReadmeOptionsTableTest {

  private static final Path README = Path.of("..", "README.md");
  private static final String START = "<!-- hotpath-options:start -->\n";
  private static final String END = "<!-- hotpath-options:end -->";

  @Test
  void readmeOptionsTableMatchesTheDeclarations() throws Exception {
    String readme = Files.readString(README);
    int start = readme.indexOf(START) + START.length();
    int end = readme.indexOf(END);
    String expected = table(prepareAgent());
    if (Boolean.getBoolean("hotpath.updateReadme")) {
      Files.writeString(README, readme.substring(0, start) + expected + readme.substring(end));
      return;
    }
    assertEquals(
        expected,
        readme.substring(start, end),
        "README options table is stale; regenerate it with: mvn verify -pl agent,maven-plugin -am"
            + " -Dtest=ReadmeOptionsTableTest -Dsurefire.failIfNoSpecifiedTests=false"
            + " -Dhotpath.updateReadme=true");
  }

  static String table(MojoDescriptor mojo) {
    StringBuilder text =
        new StringBuilder(
            "| Option | Scope | Agent arg | Maven property / element | Default | Description |\n"
                + "| :--- | :--- | :--- | :--- | :--- | :--- |\n");
    for (HotpathOption option : HotpathOption.values()) {
      text.append("| `")
          .append(option.key())
          .append("` | ")
          .append(scope(option.scope()))
          .append(" | ")
          .append(option.scope() == Scope.PLUGIN_ONLY ? "n/a" : "`" + option.key() + "=`")
          .append(" | ")
          .append(maven(mojo, option))
          .append(" | ")
          .append(defaults(option))
          .append(" | ")
          .append(option.description().replace("\n", " "))
          .append(" |\n");
    }
    return text.toString();
  }

  private static String scope(Scope scope) {
    switch (scope) {
      case AGENT_ONLY:
        return "Agent only";
      case PLUGIN_ONLY:
        return "Plugin only";
      default:
        return "Agent + Plugin";
    }
  }

  private static String maven(MojoDescriptor mojo, HotpathOption option) {
    if (option.scope() == Scope.AGENT_ONLY) {
      return "n/a";
    }
    PlexusConfiguration entry = mojo.getMojoConfiguration().getChild(option.key(), false);
    String property = entry == null ? null : entry.getValue();
    String element = "`<" + option.key() + ">`";
    return property == null
        ? element
        : "`" + property.replace("${", "").replace("}", "") + "` / " + element;
  }

  private static String defaults(HotpathOption option) {
    if (option.scope() == Scope.PLUGIN_ONLY) {
      return option.effectivePluginDefault();
    }
    return option.defaultValue() + option.pluginDefault().map(d -> "; plugins: " + d).orElse("");
  }

  private static MojoDescriptor prepareAgent() throws Exception {
    try (InputStream in =
            ReadmeOptionsTableTest.class.getResourceAsStream("/META-INF/maven/plugin.xml");
        Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
      PluginDescriptor descriptor = new PluginDescriptorBuilder().build(reader);
      return descriptor.getMojo("prepare-agent");
    }
  }
}
