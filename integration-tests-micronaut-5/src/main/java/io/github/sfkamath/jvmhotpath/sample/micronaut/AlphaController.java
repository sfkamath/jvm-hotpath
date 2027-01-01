package io.github.sfkamath.jvmhotpath.sample.micronaut;

import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;

/** Flush fixture: {@code MicronautFlushIT} finds the lines it asserts by their marker comments. */
@Controller("/alpha")
public class AlphaController {

  @Get
  public String index() {
    return "alpha"; // hotpath:alpha-index
  }

  @Get("/repeat/{times}")
  public String repeat(int times) {
    StringBuilder text = new StringBuilder();
    for (int i = 0; i < times; i++) {
      text.append('a'); // hotpath:alpha-repeat
    }
    return text.toString();
  }
}
