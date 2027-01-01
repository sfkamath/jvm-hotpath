package io.github.sfkamath.jvmhotpath;

import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;

public class ExecutionCountTransformer implements ClassFileTransformer {

  private static final Logger LOGGER = Logger.getLogger(ExecutionCountTransformer.class.getName());

  private final ExecutionCounterAgent agent;
  private final Map<ClassLoader, Boolean> storeVisibility =
      Collections.synchronizedMap(new WeakHashMap<>());

  public ExecutionCountTransformer(ExecutionCounterAgent agent) {
    this.agent = agent;
  }

  @Override
  public byte[] transform(
      ClassLoader loader,
      String className,
      Class<?> classBeingRedefined,
      ProtectionDomain protectionDomain,
      byte[] classfileBuffer) {
    // Bootstrap and platform classes cannot see the counter store: instrumenting one crashes the
    // JVM, which an unfiltered run would otherwise do during startup.
    if (className == null || loader == null || loader == ClassLoader.getPlatformClassLoader()) {
      return null;
    }

    if (!InstrumentationFilter.inScope(
        className,
        agent.getAvailableSources(),
        agent.getIncludePackages(),
        agent.getExcludePackages())) {
      LOGGER.log(Level.FINEST, "[INSTRUMENT] Skipped (out of scope): {0}", className);
      return null;
    }

    if (!seesCounterStore(loader)) {
      recordUncounted(
          className,
          classBeingRedefined,
          "class loader " + loader.getClass().getName() + " cannot see the agent");
      return null;
    }

    try {
      if (agent.isVerbose()) {
        LOGGER.log(Level.INFO, "[INSTRUMENT] Attempting: {0}", className);
      }
      ClassReader cr = new ClassReader(classfileBuffer);
      ClassWriter cw = new ClassWriter(cr, ClassWriter.COMPUTE_MAXS);
      ExecutionCountClassVisitor visitor = new ExecutionCountClassVisitor(cw, className);
      cr.accept(visitor, ClassReader.EXPAND_FRAMES);
      byte[] result = cw.toByteArray();
      /*
       * Only now is the rewrite known to have succeeded. Registering the denominator earlier
       * would count lines of a class that fell back to its original, uninstrumented bytes.
       * For classes already covered by the up-front classfile scan this is a no-op merge; it
       * matters for runtime-generated classes that never appear on the classpath.
       */
      ExecutionCountStore.recordInstrumentedLines(
          className.replace('/', '.'), visitor.getInstrumentedLines());
      if (agent.isVerbose()) {
        LOGGER.log(Level.INFO, "[INSTRUMENT] Success: {0}", className);
      }
      if (classBeingRedefined == null) {
        ExecutionCountStore.recordLoad(true);
      }
      return result;
    } catch (Throwable t) {
      recordUncounted(
          className,
          classBeingRedefined,
          "bytecode could not be rewritten: "
              + t.getClass().getSimpleName()
              + (t.getMessage() == null ? "" : ": " + t.getMessage()));
      LOGGER.log(Level.WARNING, "[INSTRUMENT] Failed, lines not measured: " + className, t);
      return null;
    }
  }

  private static void recordUncounted(String className, Class<?> redefined, String reason) {
    ExecutionCountStore.recordUncounted(className.replace('/', '.'), reason);
    if (redefined == null) {
      ExecutionCountStore.recordLoad(false);
    }
  }

  /**
   * Whether classes of this loader would link against the store the agent reads. An isolated loader
   * would not, and its instrumented classes would throw {@code NoClassDefFoundError} when run. The
   * loader is asked rather than its parent chain inspected, since loaders may delegate otherwise.
   *
   * <p>Limitations: asking calls {@code loadClass} while another class is being defined, and the
   * first answer holds for the loader's lifetime, so a loader that gains sight of the agent later
   * stays uninstrumented.
   */
  private boolean seesCounterStore(ClassLoader loader) {
    if (loader == ClassLoader.getSystemClassLoader()) {
      return true;
    }
    Boolean known = storeVisibility.get(loader);
    if (known != null) {
      return known;
    }
    boolean visible;
    try {
      visible = loader.loadClass(ExecutionCountStore.class.getName()) == ExecutionCountStore.class;
    } catch (ClassNotFoundException | LinkageError | RuntimeException e) {
      LOGGER.log(Level.FINE, "Counter store not loadable from " + loader, e);
      visible = false;
    }
    if (!visible) {
      LOGGER.log(
          Level.WARNING,
          "Not instrumenting classes of {0}: it cannot see the agent''s classes",
          loader.getClass().getName());
    }
    storeVisibility.put(loader, visible);
    return visible;
  }
}
