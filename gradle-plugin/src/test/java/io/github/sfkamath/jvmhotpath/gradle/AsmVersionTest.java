package io.github.sfkamath.jvmhotpath.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class AsmVersionTest {

  // --- Known good versions ---

  @Test
  void asm90SupportsJava16() {
    assertEquals(16, JvmHotpathPlugin.maxJavaSupportedByAsm("9.0"));
  }

  @Test
  void asm91SupportsJava17() {
    assertEquals(17, JvmHotpathPlugin.maxJavaSupportedByAsm("9.1"));
  }

  @Test
  void asm95SupportsJava21() {
    assertEquals(21, JvmHotpathPlugin.maxJavaSupportedByAsm("9.5"));
  }

  @Test
  void asm97SupportsJava23() {
    assertEquals(23, JvmHotpathPlugin.maxJavaSupportedByAsm("9.7"));
  }

  @Test
  void asm991SupportsJava25() {
    // patch segment ignored — only major.minor matter
    assertEquals(25, JvmHotpathPlugin.maxJavaSupportedByAsm("9.9.1"));
  }

  // --- Pre-9.x ---

  @Test
  void asm8SupportsAtMostJava15() {
    assertEquals(15, JvmHotpathPlugin.maxJavaSupportedByAsm("8.0"));
  }

  @Test
  void asm7SupportsAtMostJava15() {
    assertEquals(15, JvmHotpathPlugin.maxJavaSupportedByAsm("7.0"));
  }

  // --- Future major (10+) ---

  @Test
  void asm10TreatedAsUnbounded() {
    assertEquals(Integer.MAX_VALUE, JvmHotpathPlugin.maxJavaSupportedByAsm("10.0"));
  }

  // --- Unparseable ---

  @Test
  void missingMinorReturnsNegative() {
    assertEquals(-1, JvmHotpathPlugin.maxJavaSupportedByAsm("9"));
  }

  @Test
  void nonNumericReturnsNegative() {
    assertEquals(-1, JvmHotpathPlugin.maxJavaSupportedByAsm("unknown"));
  }

  @Test
  void emptyReturnsNegative() {
    assertEquals(-1, JvmHotpathPlugin.maxJavaSupportedByAsm(""));
  }
}
