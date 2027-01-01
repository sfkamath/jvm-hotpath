package io.github.sfkamath.jvmhotpath.scheduled;

import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * A scheduled-only application: no web server, so once {@code main} returns only the scheduler's
 * threads remain. With {@code --spring.threads.virtual.enabled=true} those are virtual, and so
 * daemon, threads. {@code ScheduledKeepAliveIT} runs it with and without virtual threads and {@code
 * keepAlive}.
 */
@SpringBootApplication
@EnableScheduling
public class ScheduledApp {
  public static final String MAIN_RETURNED = "scheduled main returned";

  public static void main(String[] args) {
    new SpringApplicationBuilder(ScheduledApp.class).web(WebApplicationType.NONE).run(args);
    System.out.println(MAIN_RETURNED);
  }
}
