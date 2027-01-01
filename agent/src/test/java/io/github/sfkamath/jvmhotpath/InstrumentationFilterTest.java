package io.github.sfkamath.jvmhotpath;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class InstrumentationFilterTest {

  private static final String AGENT_ROOT = "io/github/sfkamath/jvmhotpath";

  /**
   * Every class the agent ships must stay out of scope even when the user instruments the agent's
   * own root package, otherwise counting would recurse through the counter store.
   */
  @Test
  void everyAgentClassIsOutOfScopeUnderTheAgentRootPackage() throws Exception {
    List<String> instrumentable;
    try (Stream<Path> files = Files.walk(agentClassesRoot())) {
      instrumentable =
          files
              .filter(file -> file.toString().endsWith(".class"))
              .map(this::internalName)
              .filter(name ->
                  InstrumentationFilter.inScope(name, Set.of(), List.of(AGENT_ROOT), List.of()))
              .collect(Collectors.toList());
    }
    assertEquals(List.of(), instrumentable);
  }

  @Test
  void sampleClassUnderTheAgentRootStaysInScope() {
    assertTrue(
        InstrumentationFilter.inScope(
            AGENT_ROOT + "/sample/Greeter", Set.of(), List.of(AGENT_ROOT), List.of()));
  }

  private Path classesDir() throws URISyntaxException {
    return ClassPathEntries.location(InstrumentationFilter.class);
  }

  private Path agentClassesRoot() throws URISyntaxException {
    return classesDir().resolve(AGENT_ROOT);
  }

  private String internalName(Path classFile) {
    try {
      String relative = classesDir().relativize(classFile).toString().replace('\\', '/');
      return relative.substring(0, relative.length() - ".class".length());
    } catch (URISyntaxException e) {
      throw new IllegalStateException(e);
    }
  }
}
