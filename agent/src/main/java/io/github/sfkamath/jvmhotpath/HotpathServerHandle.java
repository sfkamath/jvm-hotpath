package io.github.sfkamath.jvmhotpath;

import io.github.sfkamath.jvmhotpath.server.HotpathServer;

final class HotpathServerHandle implements AutoCloseable {
  HotpathServerHandle(int port) {
    if (port >= 0) {
      HotpathServer.start(port);
    }
  }

  @Override
  public void close() {
    HotpathServer.stop();
  }
}
