package com.example.lifecycle;

/**
 * Application for {@code AppendRunsIT}: runs one line a known number of times, over several
 * flushes.
 */
public final class AppendProbe {
  public static final int TICKS = 300;
  private static int ticks;

  public static void main(String[] args) throws InterruptedException {
    for (int i = 0; i < TICKS; i++) {
      tick();
      Thread.sleep(5);
    }
  }

  private static void tick() {
    ticks++;
  }

  private AppendProbe() {}
}
