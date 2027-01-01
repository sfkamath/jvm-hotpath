package io.github.sfkamath.jvmhotpath;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class AgentHelpTest {

  @Test
  void helpIsRequestedOnlyByTheBareHelpArgument() {
    assertTrue(AgentHelp.isRequested("help"));
    assertTrue(AgentHelp.isRequested(" Help "));
    assertFalse(AgentHelp.isRequested(null));
    assertFalse(AgentHelp.isRequested(""));
    assertFalse(AgentHelp.isRequested("packages=help"));
  }

  @Test
  void textListsEveryDeclaredOptionWithItsDescription() {
    String text = AgentHelp.text();
    for (HotpathOption option : HotpathOption.values()) {
      assertEquals(option, HotpathOption.of(option.key()).orElseThrow());
      if (option.scope() != HotpathOption.Scope.PLUGIN_ONLY) {
        assertTrue(text.contains(option.key() + "=" + option.valueHint()), option.key());
      }
    }
    assertTrue(
        text.contains("\n" + " ".repeat(AgentHelp.column()) + "delta stream."),
        "continuation indent");
  }

  @Test
  void unknownKeyIsNotAnOption() {
    assertTrue(HotpathOption.of("nope").isEmpty());
  }

  @Test
  void textGroupsOptionsByScope() {
    String text = AgentHelp.text();
    int agentOnly = text.indexOf("Agent-only options:");
    int shared = text.indexOf("Options shared with the Maven and Gradle plugins:");
    assertTrue(agentOnly >= 0 && agentOnly < shared, text);
    assertTrue(text.indexOf("classpath=") > agentOnly && text.indexOf("classpath=") < shared);
    assertTrue(text.indexOf("flushInterval=") > shared);
  }

  @Test
  void agentOnlyTextOmitsSharedOptions() {
    String text = AgentHelp.agentOnlyText();
    assertTrue(text.contains("classpath="));
    assertFalse(text.contains("flushInterval="));
  }

  @Test
  void textShowsAgentDefaultsAndWhatThePluginsAssumeInstead() {
    String text = AgentHelp.text();
    assertTrue(text.contains("Default: false; via the plugins: false"), text);
    assertTrue(text.contains("via the plugins: the project's own group"), text);
    assertTrue(text.contains("keepAlive=<bool>"));
    String keepAlive = AgentHelp.describe(HotpathOption.KEEP_ALIVE, false);
    assertTrue(keepAlive.contains("Requires port="), keepAlive);
    assertTrue(keepAlive.contains("Default: false"), keepAlive);
  }

  @Test
  void pluginOnlyOptionsAreNotHotpathOptions() {
    assertFalse(AgentHelp.text().contains("instrumentDuringTests"));
    assertFalse(AgentHelp.text().contains("skip="));
    assertEquals(HotpathOption.Scope.PLUGIN_ONLY, HotpathOption.SKIP.scope());
    // An agent argument naming a plugin-only option is unknown and must not change the run.
    new ExecutionCounterAgent().parseArguments("skip=true,instrumentDuringTests=true");
  }
}
