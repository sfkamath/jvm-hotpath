package io.github.sfkamath.jvmhotpath.scheduled;

import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** The application's only work. */
@Component
public class Ticker {
  public static final String TICK = "tick ";
  private final AtomicInteger ticks = new AtomicInteger();

  @Scheduled(fixedDelay = 200)
  void tick() {
    System.out.println(TICK + ticks.incrementAndGet());
  }
}
