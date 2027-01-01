package io.github.sfkamath.jvmhotpath;

import java.util.HashSet;
import java.util.Set;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** ASM ClassVisitor that instruments methods to record line executions. */
public class ExecutionCountClassVisitor extends ClassVisitor {

  private String className;

  /**
   * Lines this visitor actually emitted a counter for. Exposed so the transformer can register them
   * as the coverage denominator only after the rewritten class verifies — registering at visit time
   * would inflate the denominator with lines of a class whose transform later failed and fell back
   * to the original bytes.
   */
  private final Set<Integer> instrumentedLines = new HashSet<>();

  public ExecutionCountClassVisitor(ClassVisitor cv) {
    super(Opcodes.ASM9, cv);
  }

  public ExecutionCountClassVisitor(ClassVisitor cv, String className) {
    super(Opcodes.ASM9, cv);
    this.className = className.replace('/', '.');
  }

  @Override
  public void visit(
      int version,
      int access,
      String name,
      String signature,
      String superName,
      String[] interfaces) {
    if (this.className == null) {
      this.className = name.replace('/', '.');
    }
    ExecutionCountStore.recordClassAccess(name.replace('/', '.'), access);
    super.visit(version, access, name, signature, superName, interfaces);
  }

  @Override
  public MethodVisitor visitMethod(
      int access, String name, String descriptor, String signature, String[] exceptions) {
    MethodVisitor mv = super.visitMethod(access, name, descriptor, signature, exceptions);
    if (mv == null) {
      return null;
    }
    return new ExecutionCountMethodVisitor(mv, className, instrumentedLines);
  }

  /** The distinct lines that received a counter. Valid once the class has been fully visited. */
  Set<Integer> getInstrumentedLines() {
    return instrumentedLines;
  }
}
