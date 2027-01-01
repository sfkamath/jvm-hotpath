package io.github.sfkamath.jvmhotpath;

import java.util.Set;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** MethodVisitor that injects execution counting code at each line. */
class ExecutionCountMethodVisitor extends MethodVisitor {

  private final String className;
  private final Set<Integer> instrumentedLines;

  /**
   * Line number deferred from visitLineNumber, waiting to be emitted after any stackmap frame that
   * may follow at the same bytecode position. -1 means no counter is pending.
   *
   * <p>Background: javac can emit LineNumberTable entries at the same bytecode offset as a
   * StackMapTable frame, in either order. When EXPAND_FRAMES feeds visitLineNumber before
   * visitFrame, naively inserting counter bytecode in visitLineNumber displaces the frame by 9
   * bytes — causing a "Expecting a stackmap frame at branch target N" VerifyError. By deferring
   * emission until visitFrame (flushed after super.visitFrame) or the next real instruction, the
   * counter always lands after the frame regardless of order.
   */
  private int pendingLine = -1;

  ExecutionCountMethodVisitor(MethodVisitor mv, String className, Set<Integer> instrumentedLines) {
    super(Opcodes.ASM9, mv);
    this.className = className;
    this.instrumentedLines = instrumentedLines;
  }

  @Override
  public void visitLineNumber(int line, Label start) {
    pendingLine = line;
    super.visitLineNumber(line, start);
  }

  @Override
  public void visitFrame(int type, int numLocal, Object[] local, int numStack, Object[] stack) {
    super.visitFrame(type, numLocal, local, numStack, stack);
    /*
     * Do not flush here. A frame can be followed by a NEW whose uninitialized value is described
     * by a later frame. Emitting a counter before that NEW changes its bytecode offset while the
     * pass-through frame still points at the old offset, causing "bad offset for Uninitialized".
     * The next real instruction flushes the counter; visitTypeInsn handles NEW specially by
     * emitting it first.
     */
  }

  @Override
  public void visitMaxs(int maxStack, int maxLocals) {
    // A trailing line entry with no instruction is not instrumentable.
    pendingLine = -1;
    super.visitMaxs(maxStack, maxLocals);
  }

  private void emitPendingCounter() {
    if (pendingLine >= 0) {
      int line = pendingLine;
      pendingLine = -1; // clear before emitting to prevent re-entrancy
      // Counted here rather than in visitLineNumber: a line whose counter is never flushed
      // (no instruction follows it) is not instrumented and must not enter the denominator.
      instrumentedLines.add(line);
      mv.visitLdcInsn(className);
      mv.visitLdcInsn(line);
      mv.visitMethodInsn(
          Opcodes.INVOKESTATIC,
          "io/github/sfkamath/jvmhotpath/ExecutionCountStore",
          "recordExecution",
          "(Ljava/lang/String;I)V",
          false);
    }
  }

  /*
   * ── Real instruction overrides ─────────────────────────────────────────────
   * Each flushes the pending counter before delegating, ensuring the counter
   * always precedes the first instruction of each line.
   */

  @Override
  public void visitInsn(int opcode) {
    emitPendingCounter();
    super.visitInsn(opcode);
  }

  @Override
  public void visitIntInsn(int opcode, int operand) {
    emitPendingCounter();
    super.visitIntInsn(opcode, operand);
  }

  @Override
  public void visitVarInsn(int opcode, int var) {
    emitPendingCounter();
    super.visitVarInsn(opcode, var);
  }

  @Override
  public void visitTypeInsn(int opcode, String type) {
    if (opcode == Opcodes.NEW) {
      /*
       * A StackMapTable Uninitialized(offset) verification type points at the bytecode offset
       * of its NEW. ASM (with EXPAND_FRAMES + pass-through frames) binds that frame's label to
       * whatever instruction is emitted next after the NEW's position. Emitting counter bytecode
       * BEFORE the NEW would rebind the label to our injected LDC, leaving the Uninitialized
       * offset pointing at a non-NEW opcode -> "bad offset for Uninitialized" / ClassFormatError.
       * So emit the NEW first (keeping the label on it), then the counter. The injected call is
       * stack-neutral and does not touch the uninitialized reference sitting deeper on the stack.
       */
      super.visitTypeInsn(opcode, type);
      emitPendingCounter();
    } else {
      emitPendingCounter();
      super.visitTypeInsn(opcode, type);
    }
  }

  @Override
  public void visitFieldInsn(int opcode, String owner, String name, String descriptor) {
    emitPendingCounter();
    super.visitFieldInsn(opcode, owner, name, descriptor);
  }

  @Override
  public void visitMethodInsn(
      int opcode, String owner, String name, String descriptor, boolean isInterface) {
    emitPendingCounter();
    super.visitMethodInsn(opcode, owner, name, descriptor, isInterface);
  }

  @Override
  public void visitInvokeDynamicInsn(
      String name,
      String descriptor,
      Handle bootstrapMethodHandle,
      Object... bootstrapMethodArguments) {
    emitPendingCounter();
    super.visitInvokeDynamicInsn(name, descriptor, bootstrapMethodHandle, bootstrapMethodArguments);
  }

  @Override
  public void visitJumpInsn(int opcode, Label label) {
    emitPendingCounter();
    super.visitJumpInsn(opcode, label);
  }

  @Override
  public void visitLdcInsn(Object value) {
    emitPendingCounter();
    super.visitLdcInsn(value);
  }

  @Override
  public void visitIincInsn(int var, int increment) {
    emitPendingCounter();
    super.visitIincInsn(var, increment);
  }

  @Override
  public void visitTableSwitchInsn(int min, int max, Label dflt, Label... labels) {
    emitPendingCounter();
    super.visitTableSwitchInsn(min, max, dflt, labels);
  }

  @Override
  public void visitLookupSwitchInsn(Label dflt, int[] keys, Label[] labels) {
    emitPendingCounter();
    super.visitLookupSwitchInsn(dflt, keys, labels);
  }

  @Override
  public void visitMultiANewArrayInsn(String descriptor, int numDimensions) {
    emitPendingCounter();
    super.visitMultiANewArrayInsn(descriptor, numDimensions);
  }
}
