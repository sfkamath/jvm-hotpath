package io.github.sfkamath.jvmhotpath.gradle;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.gradle.api.Project;
import org.gradle.api.logging.Logging;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;

class DeprecatedNamesTest {

  private static JvmHotpathExtension extension() {
    Project project = ProjectBuilder.builder().build();
    JvmHotpathExtension extension = project.getObjects().newInstance(JvmHotpathExtension.class);
    extension.getInstrumentDuringTests().convention(false);
    return extension;
  }

  @Test
  void oldInstrumentTestsNameStillAttachesTheAgentToTests() {
    JvmHotpathExtension extension = extension();
    extension.getInstrumentTests().set(true);
    assertTrue(JvmHotpathPlugin.instrumentDuringTests(extension, Logging.getLogger(getClass())));
  }

  @Test
  void neitherNameLeavesTheTestJvmAlone() {
    assertFalse(JvmHotpathPlugin.instrumentDuringTests(extension(), Logging.getLogger(getClass())));
  }
}
