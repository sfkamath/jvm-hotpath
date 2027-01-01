package io.github.sfkamath.jvmhotpath.maven;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import org.junit.jupiter.api.Test;

class PrepareAgentMojoDeprecatedNamesTest {

  @Test
  void oldInstrumentTestsNameStillAttachesTheAgentToTests() throws Exception {
    PrepareAgentMojo mojo = new PrepareAgentMojo();
    set(mojo, "propertyName", "argLine");
    set(mojo, "instrumentTests", true);

    call(mojo, "applyDeprecatedNames");

    assertEquals(true, get(mojo, "instrumentDuringTests"));
    assertEquals("argLine", call(mojo, "resolvePropertyName"));
  }

  @Test
  void withoutEitherNameTheAgentStaysOffTheTestJvm() throws Exception {
    PrepareAgentMojo mojo = new PrepareAgentMojo();
    set(mojo, "propertyName", "argLine");

    call(mojo, "applyDeprecatedNames");

    assertEquals("jvmHotpathAgentArg", call(mojo, "resolvePropertyName"));
  }

  private static void set(Object target, String name, Object value) throws Exception {
    Field field = PrepareAgentMojo.class.getDeclaredField(name);
    field.setAccessible(true);
    field.set(target, value);
  }

  private static Object get(Object target, String name) throws Exception {
    Field field = PrepareAgentMojo.class.getDeclaredField(name);
    field.setAccessible(true);
    return field.get(target);
  }

  private static Object call(Object target, String name) throws Exception {
    Method method = PrepareAgentMojo.class.getDeclaredMethod(name);
    method.setAccessible(true);
    return method.invoke(target);
  }
}
