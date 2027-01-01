package io.github.sfkamath.jvmhotpath.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.sfkamath.jvmhotpath.HotpathOption;
import java.beans.Introspector;
import java.lang.reflect.Method;
import org.gradle.api.Project;
import org.gradle.api.provider.Property;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;

class ExtensionDefaultsTest {

  /** Every boolean and number property starts at the plugin default declared in HotpathOption. */
  @Test
  void conventionsAgreeWithTheDeclaredPluginDefaults() throws Exception {
    Project project = ProjectBuilder.builder().build();
    project.getPluginManager().apply(JvmHotpathPlugin.class);
    JvmHotpathExtension extension = project.getExtensions().getByType(JvmHotpathExtension.class);
    for (Method getter : JvmHotpathExtension.class.getMethods()) {
      if (getter.isAnnotationPresent(Deprecated.class)
          || !Property.class.isAssignableFrom(getter.getReturnType())) {
        continue;
      }
      HotpathOption option =
          HotpathOption.of(Introspector.decapitalize(getter.getName().substring(3))).orElseThrow();
      Object value = ((Property<?>) getter.invoke(extension)).get();
      if (value instanceof Boolean || value instanceof Integer) {
        assertEquals(option.effectivePluginDefault(), value.toString(), option.key());
      }
    }
  }
}
