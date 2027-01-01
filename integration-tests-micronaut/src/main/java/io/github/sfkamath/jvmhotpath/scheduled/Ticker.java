package io.github.sfkamath.jvmhotpath.scheduled;

import io.micronaut.context.annotation.Requires;
import io.micronaut.scheduling.annotation.Scheduled;
import jakarta.inject.Singleton;
import java.util.concurrent.atomic.AtomicInteger;

/** The application's only work. Required environment keeps it out of the module's other tests. */
@Singleton
@Requires(env = ScheduledApp.ENVIRONMENT)
public class Ticker {
  public static final String TICK = "tick ";
  private final AtomicInteger ticks = new AtomicInteger();

  @Scheduled(fixedDelay = "200ms")
  void tick() {
    System.out.println(TICK + ticks.incrementAndGet());
  }
}
