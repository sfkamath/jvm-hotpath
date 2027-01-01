package io.github.sfkamath.jvmhotpath;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** A second process that holds a report lock until its input closes. */
public final class LockHolder {
  static final String LOCKED = "locked";

  public static void main(String[] args) throws IOException {
    try (FileChannel channel =
            FileChannel.open(
                Path.of(args[0]), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        FileLock lock = channel.lock()) {
      System.out.println(LOCKED);
      while (System.in.read() >= 0) {
        // Hold until the test closes the pipe.
      }
    }
  }

  private LockHolder() {}
}
