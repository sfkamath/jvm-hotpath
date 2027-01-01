package io.github.sfkamath.jvmhotpath;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

class ExecutionCountClassVisitorTest {

  @Test
  void testVisitorWithLineNumbers() {
    ClassWriter cw = new ClassWriter(0);
    ExecutionCountClassVisitor visitor = new ExecutionCountClassVisitor(cw, "com/example/Test");

    visitor.visit(
        Opcodes.V11, Opcodes.ACC_PUBLIC, "com/example/Test", null, "java/lang/Object", null);

    MethodVisitor mv = visitor.visitMethod(Opcodes.ACC_PUBLIC, "run", "()V", null, null);
    mv.visitCode();
    Label l0 = new Label();
    mv.visitLabel(l0);
    mv.visitLineNumber(10, l0); // Should trigger instrumentation
    mv.visitInsn(Opcodes.RETURN);
    mv.visitMaxs(1, 1);
    mv.visitEnd();

    visitor.visitEnd();

    byte[] instrumented = cw.toByteArray();
    assertTrue(instrumented.length > 0);
    // The fact it didn't crash is good, but we could theoretically inspect bytecode here
  }

  @Test
  void testVisitorWithoutLineNumbers() {
    ClassWriter cw = new ClassWriter(0);
    ExecutionCountClassVisitor visitor = new ExecutionCountClassVisitor(cw, "com/example/NoLines");

    visitor.visit(
        Opcodes.V11, Opcodes.ACC_PUBLIC, "com/example/NoLines", null, "java/lang/Object", null);
    MethodVisitor mv = visitor.visitMethod(Opcodes.ACC_PUBLIC, "run", "()V", null, null);
    mv.visitCode();
    mv.visitInsn(Opcodes.RETURN);
    mv.visitMaxs(1, 1);
    mv.visitEnd();
    visitor.visitEnd();

    assertNotNull(cw.toByteArray());
  }

  /**
   * Regression: instrumenting a {@code new X(<branch>)} expression must not break the StackMapTable
   * Uninitialized verification type. A ternary inside a constructor argument leaves the
   * uninitialized object live on the operand stack at the branch-merge frame, which the verifier
   * records as {@code Uninitialized(offset-of-NEW)}. Injecting counter bytecode before the NEW
   * rebinds that offset to a non-NEW opcode and the class fails verification with "bad offset for
   * Uninitialized" (java.lang.ClassFormatError). The instrumented class must still load, verify and
   * run correctly.
   */
  @Test
  void instrumentedNewWithBranchArgStillVerifies() throws Exception {
    JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
    assumeTrue(compiler != null, "JDK compiler required for this test");

    String internalName = "com/hotpathtest/NewInArgsSample";
    String binaryName = "com.hotpathtest.NewInArgsSample";
    String source =
        "package com.hotpathtest;\n"
            + "public class NewInArgsSample {\n"
            + "  public static String make(boolean flag) {\n"
            + "    return new StringBuilder(\n"
            + "            flag\n"
            + "                ? \"a\"\n"
            + "                : \"b\")\n"
            + "        .append(\"x\")\n"
            + "        .toString();\n"
            + "  }\n"
            + "}\n";

    byte[] original = compile(compiler, internalName, source);

    // Mirror the agent's exact transform pipeline (EXPAND_FRAMES + COMPUTE_MAXS, pass-through
    // frames) so the test exercises the real frame-handling path, not a synthetic one.
    ClassReader cr = new ClassReader(original);
    ClassWriter cw = new ClassWriter(cr, ClassWriter.COMPUTE_MAXS);
    cr.accept(new ExecutionCountClassVisitor(cw, internalName), ClassReader.EXPAND_FRAMES);
    byte[] instrumented = cw.toByteArray();

    ExecutionCountStore.reset();

    SingleClassLoader loader =
        new SingleClassLoader(getClass().getClassLoader(), binaryName, instrumented);
    Class<?> clazz = Class.forName(binaryName, true, loader); // triggers verification
    Method make = clazz.getMethod("make", boolean.class);

    // Both branches must execute correctly with no ClassFormatError/VerifyError.
    assertEquals("ax", make.invoke(null, true));
    assertEquals("bx", make.invoke(null, false));

    // Counter bytecode was actually injected for this class.
    Map<String, Map<Integer, Long>> snapshot = ExecutionCountStore.getAllCountersSnapshot();
    assertTrue(
        snapshot.containsKey(binaryName) && !snapshot.get(binaryName).isEmpty(),
        "expected recorded line executions for " + binaryName + ", got " + snapshot.keySet());
  }

  /**
   * Regression: a line entry before a stack-map frame must not be flushed before a later NEW. javac
   * emits this shape for a conditional constructor argument inside a try block, and the handler's
   * frame carries the constructor's uninitialized value by the NEW's original offset.
   */
  @Test
  void lineBeforeFrameAndNewStillVerifies() throws Exception {
    JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
    assumeTrue(compiler != null, "JDK compiler required for this test");

    String internalName = "com/hotpathtest/RetryShapeSample";
    String binaryName = "com.hotpathtest.RetryShapeSample";
    String source =
        "package com.hotpathtest;\n"
            + "public class RetryShapeSample {\n"
            + "  public static String make(String summary) throws java.io.IOException {\n"
            + "    try {\n"
            + "      if (summary == null) {\n"
            + "        throw new java.io.IOException(\n"
            + "            summary == null ? \"no text\" : summary.length() + \" characters\");\n"
            + "      }\n"
            + "      return summary;\n"
            + "    } catch (java.io.IOException e) {\n"
            + "      return e.getMessage();\n"
            + "    }\n"
            + "  }\n"
            + "}\n";

    byte[] original = compile(compiler, internalName, source);
    ClassReader cr = new ClassReader(original);
    ClassWriter cw = new ClassWriter(cr, ClassWriter.COMPUTE_MAXS);
    cr.accept(new ExecutionCountClassVisitor(cw, internalName), ClassReader.EXPAND_FRAMES);
    byte[] instrumented = cw.toByteArray();

    ExecutionCountStore.reset();
    SingleClassLoader loader =
        new SingleClassLoader(getClass().getClassLoader(), binaryName, instrumented);
    Class<?> clazz = Class.forName(binaryName, true, loader);
    Method make = clazz.getMethod("make", String.class);

    assertEquals("no text", make.invoke(null, new Object[] {null}));
    assertEquals("a usable summary", make.invoke(null, "a usable summary"));
  }

  private static byte[] compile(JavaCompiler compiler, String internalName, String source)
      throws Exception {
    Path srcDir = Files.createTempDirectory("hp-src");
    Path outDir = Files.createTempDirectory("hp-out");
    Path srcFile =
        srcDir.resolve(internalName.substring(internalName.lastIndexOf('/') + 1) + ".java");
    Files.writeString(srcFile, source);

    int rc = compiler.run(null, null, null, "-g", "-d", outDir.toString(), srcFile.toString());
    assertEquals(0, rc, "javac failed to compile sample");

    return Files.readAllBytes(outDir.resolve(internalName + ".class"));
  }

  /** Loads exactly one given class from bytes; delegates everything else to the parent. */
  private static final class SingleClassLoader extends ClassLoader {
    private final String binaryName;
    private final byte[] bytes;

    SingleClassLoader(ClassLoader parent, String binaryName, byte[] bytes) {
      super(parent);
      this.binaryName = binaryName;
      this.bytes = bytes;
    }

    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
      if (name.equals(binaryName)) {
        return defineClass(name, bytes, 0, bytes.length);
      }
      return super.findClass(name);
    }
  }
}
