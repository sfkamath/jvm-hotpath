package io.github.sfkamath.jvmhotpath.report;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * How many in-scope classes loaded, and how many of those got line counters. A class counts once
 * per loader that defines it and once per appended run.
 */
public final class ClassLoads {
  public final long loaded;
  public final long measured;

  @JsonCreator
  public ClassLoads(@JsonProperty("loaded") long loaded, @JsonProperty("measured") long measured) {
    this.loaded = loaded;
    this.measured = measured;
  }

  public ClassLoads plus(ClassLoads other) {
    return other == null ? this : new ClassLoads(loaded + other.loaded, measured + other.measured);
  }
}
