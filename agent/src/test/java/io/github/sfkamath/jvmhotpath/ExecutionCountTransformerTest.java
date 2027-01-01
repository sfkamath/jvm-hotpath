package io.github.sfkamath.jvmhotpath;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.instrument.ClassFileTransformer;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

class ExecutionCountTransformerTest {
  private static final String GREETER = "com/test/Greeter";
  private static final int LINE = 7;

  @Test
  void testTransformDelegation() throws Exception {
    ExecutionCounterAgent agent = new ExecutionCounterAgent();
    // agent defaults to NO includes/excludes, meaning EVERYTHING is instrumented unless hardcoded
    // skipped.
    ClassFileTransformer transformer = new ExecutionCountTransformer(agent);

    // Should not transform excluded packages
    byte[] noTransform =
        transformer.transform(
            ClassLoader.getSystemClassLoader(),
            "java/lang/String",
            null,
            null,
            new byte[] {1, 2, 3});
    assertNull(noTransform, "Excluded package should not be transformed");

    ClassWriter cw = new ClassWriter(0);
    cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, "com/test/MyClass", null, "java/lang/Object", null);
    cw.visitEnd();
    byte[] emptyClass = cw.toByteArray();

    byte[] transformed =
        transformer.transform(
            ClassLoader.getSystemClassLoader(), "com/test/MyClass", null, null, emptyClass);
    assertNotNull(transformed, "Included package should be transformed");
    assertTrue(transformed.length > 0);
  }

  @Test
  void neverTransformsBootstrapOrPlatformClasses() throws Exception {
    ClassFileTransformer transformer = new ExecutionCountTransformer(new ExecutionCounterAgent());

    for (ClassLoader loader : new ClassLoader[] {null, ClassLoader.getPlatformClassLoader()}) {
      assertNull(transformer.transform(loader, GREETER, null, null, greeter()));
    }
  }

  @Test
  void declinesAnIsolatedLoaderSoItsClassesStillRun() throws Exception {
    ExecutionCountStore.reset();
    ClassFileTransformer transformer = new ExecutionCountTransformer(new ExecutionCounterAgent());
    DefiningLoader isolated = new DefiningLoader(null);
    byte[] original = greeter();

    assertNull(transformer.transform(isolated, GREETER, null, null, original));
    assertEquals(1, isolated.define(original).getMethod("run").invoke(null));
    assertEquals(Set.of("com.test.Greeter"), ExecutionCountStore.getUncountedSnapshot().keySet());
  }

  @Test
  void aClassThatCannotBeWovenIsRecordedAsUncounted() throws Exception {
    ExecutionCountStore.reset();
    ClassFileTransformer transformer = new ExecutionCountTransformer(new ExecutionCounterAgent());

    assertNull(
        transformer.transform(
            ClassLoader.getSystemClassLoader(), GREETER, null, null, new byte[] {1, 2, 3}));

    assertEquals(Set.of("com.test.Greeter"), ExecutionCountStore.getUncountedSnapshot().keySet());
  }

  @Test
  void instrumentsACustomLoaderThatDelegatesToTheAgent() throws Exception {
    ExecutionCountStore.reset();
    ClassFileTransformer transformer = new ExecutionCountTransformer(new ExecutionCounterAgent());
    DefiningLoader delegating = new DefiningLoader(ClassLoader.getSystemClassLoader());

    byte[] instrumented = transformer.transform(delegating, GREETER, null, null, greeter());

    assertNotNull(instrumented);
    assertEquals(1, delegating.define(instrumented).getMethod("run").invoke(null));
    assertEquals(
        1L, ExecutionCountStore.getAllCountersSnapshot().get("com.test.Greeter").get(LINE));
  }

  /** A class with one static method, {@code int run()}, returning 1 from line {@link #LINE}. */
  private static byte[] greeter() {
    ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
    cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, GREETER, null, "java/lang/Object", null);
    MethodVisitor run =
        cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "run", "()I", null, null);
    run.visitCode();
    Label start = new Label();
    run.visitLabel(start);
    run.visitLineNumber(LINE, start);
    run.visitInsn(Opcodes.ICONST_1);
    run.visitInsn(Opcodes.IRETURN);
    run.visitMaxs(0, 0);
    run.visitEnd();
    cw.visitEnd();
    return cw.toByteArray();
  }

  private static final class DefiningLoader extends ClassLoader {
    DefiningLoader(ClassLoader parent) {
      super(parent);
    }

    Class<?> define(byte[] bytes) {
      return defineClass("com.test.Greeter", bytes, 0, bytes.length);
    }
  }
}
