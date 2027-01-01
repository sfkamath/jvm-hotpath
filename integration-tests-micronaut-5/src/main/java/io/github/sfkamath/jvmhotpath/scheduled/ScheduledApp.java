package io.github.sfkamath.jvmhotpath.scheduled;

import io.micronaut.context.ApplicationContext;

/**
 * A scheduled-only application: no embedded server, so once {@code main} returns only the
 * scheduler's threads remain. {@code ScheduledKeepAliveIT} runs it with {@code keepAlive=true}.
 */
public final class ScheduledApp {
  public static final String ENVIRONMENT = "scheduled";
  public static final String MAIN_RETURNED = "scheduled main returned";

  public static void main(String[] args) {
    ApplicationContext.builder().environments(ENVIRONMENT).start();
    System.out.println(MAIN_RETURNED);
  }

  private ScheduledApp() {}
}
