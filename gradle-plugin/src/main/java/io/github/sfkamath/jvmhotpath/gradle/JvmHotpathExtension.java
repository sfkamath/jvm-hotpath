package io.github.sfkamath.jvmhotpath.gradle;

import io.github.sfkamath.jvmhotpath.HotpathOption;
import org.gradle.api.provider.Property;

/** Configuration extension for the JVM Hotpath Gradle plugin. */
public interface JvmHotpathExtension {
  /**
   * See {@link HotpathOption#PACKAGES}.
   *
   * @return the packages property
   */
  Property<String> getPackages();

  /**
   * See {@link HotpathOption#EXCLUDE}.
   *
   * @return the exclude property
   */
  Property<String> getExclude();

  /**
   * See {@link HotpathOption#EXCLUSIONS}.
   *
   * @return the exclusions property
   */
  Property<String> getExclusions();

  /**
   * See {@link HotpathOption#FLUSH_INTERVAL}.
   *
   * @return the flushInterval property
   */
  Property<Integer> getFlushInterval();

  /**
   * See {@link HotpathOption#OUTPUT}.
   *
   * @return the output property
   */
  Property<String> getOutput();

  /**
   * See {@link HotpathOption#SOURCEPATH}.
   *
   * @return the sourcepath property
   */
  Property<String> getSourcepath();

  /**
   * See {@link HotpathOption#VERBOSE}.
   *
   * @return the verbose property
   */
  Property<Boolean> getVerbose();

  /**
   * See {@link HotpathOption#KEEP_ALIVE}.
   *
   * @return the keepAlive property
   */
  Property<Boolean> getKeepAlive();

  /**
   * See {@link HotpathOption#HTML}.
   *
   * @return the html property
   */
  Property<Boolean> getHtml();

  /**
   * See {@link HotpathOption#PORT}.
   *
   * @return the port property
   */
  Property<Integer> getPort();

  /**
   * See {@link HotpathOption#APPEND}.
   *
   * @return the append property
   */
  Property<Boolean> getAppend();

  /**
   * See {@link HotpathOption#DELTAS_ONLY}.
   *
   * @return the deltasOnly property
   */
  Property<Boolean> getDeltasOnly();

  /**
   * See {@link HotpathOption#INSTRUMENT_DURING_TESTS}.
   *
   * @return the instrumentDuringTests property
   */
  Property<Boolean> getInstrumentDuringTests();

  /**
   * Old name of {@link #getInstrumentDuringTests()}, still read with a warning.
   *
   * @return the instrumentTests property
   * @deprecated use {@link #getInstrumentDuringTests()}
   */
  @Deprecated
  Property<Boolean> getInstrumentTests();

  /**
   * See {@link HotpathOption#SKIP}.
   *
   * @return the skip property
   */
  Property<Boolean> getSkip();
}
