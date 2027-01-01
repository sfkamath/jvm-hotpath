package com.example.lifecycle;

/**
 * Application for {@code AgentLifecycleIT}: runs one line a known number of times and returns from
 * {@code main}, or with {@value #HOLD} stays up until killed. Deliberately outside the agent's
 * package, which is never instrumented.
 */
public final class LifecycleProbe {
  public static final int TICKS = 7;
  public static final String FINISHED = "probe main finished";
  public static final String HOLD = "hold";
  private static int ticks;

  public static void main(String[] args) throws InterruptedException {
    for (int i = 0; i < TICKS; i++) {
      tick();
    }
    System.out.println(FINISHED + " " + ticks);
    if (args.length > 0 && HOLD.equals(args[0])) {
      Thread.sleep(Long.MAX_VALUE);
    }
  }

  private static void tick() {
    ticks++;
  }

  private LifecycleProbe() {}
}
