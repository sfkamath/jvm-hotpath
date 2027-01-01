package io.github.sfkamath.jvmhotpath;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The class-name markers of framework-generated classes that are never instrumented, read from the
 * bundled {@code instrumentation-exclusions.properties} plus an optional user file of the same
 * format given as the {@code exclusions} agent option.
 *
 * <p>The agent's own classes stay in {@link InstrumentationFilter}: skipping them is what stops the
 * agent instrumenting its counters, so a configuration file must not be able to remove them.
 */
final class InstrumentationExclusions {

  private static final Logger LOGGER = Logger.getLogger(InstrumentationExclusions.class.getName());
  private static final String RESOURCE = "instrumentation-exclusions.properties";
  private static final String MARKERS_KEY = "generatedMarkers";

  private InstrumentationExclusions() {}

  /**
   * Returns the bundled markers followed by those in {@code userFile}. An unreadable user file is
   * reported and ignored, so a typo costs the extra markers and not the run.
   *
   * @param userFile an extra properties file, or null for the bundled markers alone
   */
  static List<String> generatedMarkers(Path userFile) {
    List<String> markers = new ArrayList<>();
    try (InputStream in = InstrumentationExclusions.class.getResourceAsStream(RESOURCE)) {
      if (in == null) {
        throw new IllegalStateException("Missing bundled resource " + RESOURCE);
      }
      markers.addAll(read(in));
    } catch (IOException e) {
      throw new IllegalStateException("Unreadable bundled resource " + RESOURCE, e);
    }
    if (userFile != null) {
      try (InputStream in = Files.newInputStream(userFile)) {
        markers.addAll(read(in));
      } catch (IOException | RuntimeException e) {
        LOGGER.log(
            Level.WARNING,
            "Ignoring exclusions file {0}: {1}",
            new Object[] {userFile, e.getMessage()});
      }
    }
    return List.copyOf(markers);
  }

  private static List<String> read(InputStream in) throws IOException {
    Properties properties = new Properties();
    properties.load(in);
    List<String> markers = new ArrayList<>();
    for (String marker : properties.getProperty(MARKERS_KEY, "").split(",", 0)) {
      String trimmed = marker.trim();
      if (!trimmed.isEmpty()) {
        markers.add(trimmed);
      }
    }
    return markers;
  }
}
