package io.github.sfkamath.jvmhotpath.gradle;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ExtensionHelpTest {

  @Test
  void extensionHelpDescribesSharedAndPluginOnlyProperties() {
    String text = JvmHotpathPlugin.extensionHelp();
    assertTrue(text.indexOf("flushInterval") < text.indexOf("plugin-only:"), text);
    assertTrue(text.indexOf("\nskip\n") > text.indexOf("plugin-only:"), text);
    assertTrue(text.contains("flushInterval\n    Regenerate the report every N seconds"), text);
    assertTrue(text.contains("exclusions\n    Properties file whose generatedMarkers"), text);
    assertTrue(
        text.contains("instrumentDuringTests\n    Also attach the agent while the tests run"),
        text);
    assertTrue(text.contains("skip\n    Skip the plugin entirely"), text);
  }
}
