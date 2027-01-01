package com.example.lifecycle;

import java.net.URL;
import java.net.URLClassLoader;

/**
 * Application for {@code AgentLifecycleIT}: runs a class the agent cannot count because its loader
 * hides the agent, and one that is too large to take counters.
 */
public final class UnmeasuredProbe {
  public static void main(String[] args) throws ReflectiveOperationException {
    URL classes = UnmeasuredProbe.class.getProtectionDomain().getCodeSource().getLocation();
    ClassLoader isolated =
        new URLClassLoader(new URL[] {classes}, ClassLoader.getPlatformClassLoader());
    run(isolated, "com.example.lifecycle.Isolated");
    run(UnmeasuredProbe.class.getClassLoader(), "com.example.lifecycle.Oversized");
    System.out.println(LifecycleProbe.FINISHED);
  }

  private static void run(ClassLoader loader, String name) throws ReflectiveOperationException {
    Class.forName(name, true, loader).getMethod("run").invoke(null);
  }

  private UnmeasuredProbe() {}
}
