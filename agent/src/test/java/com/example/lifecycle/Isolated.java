package com.example.lifecycle;

/** Run by {@link UnmeasuredProbe} through a loader that cannot see the agent. */
public final class Isolated {
  public static void run() {
    System.out.println("isolated ran");
  }

  private Isolated() {}
}
