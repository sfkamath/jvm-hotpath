package io.github.sfkamath.jvmhotpath.sample.micronaut;

import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;

/**
 * Flush fixture: called in different laps from {@link AlphaController}; {@code never} is never
 * requested, so its line must stay in the inventory with no count.
 */
@Controller("/beta")
public class BetaController {

  @Get
  public String index() {
    return "beta"; // hotpath:beta-index
  }

  @Get("/never")
  public String never() {
    return "never"; // hotpath:beta-never
  }
}
