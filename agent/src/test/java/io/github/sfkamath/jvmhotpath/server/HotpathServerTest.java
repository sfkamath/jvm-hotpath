package io.github.sfkamath.jvmhotpath.server;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class HotpathServerTest {

  @BeforeEach
  void setUp() {
    HotpathServer.stop();
  }

  @AfterEach
  void tearDown() {
    HotpathServer.stop();
  }

  @Test
  void testStartAndStop() {
    HotpathServer.start(0);
    int port = HotpathServer.getPort();
    assertTrue(port > 0, "Server should start on a valid port");

    // Second start should be a no-op or return the same port (depending on implementation)
    HotpathServer.start(0);
    int secondPort = HotpathServer.getPort();
    assertEquals(port, secondPort, "Second start should return the same port");

    HotpathServer.stop();
    // Second stop should be safe
    assertDoesNotThrow(HotpathServer::stop);
  }

  @Test
  void testBroadcastEvent() throws Exception {
    HotpathServer.start(0);
    int port = HotpathServer.getPort();
    assertTrue(port > 0);

    CountDownLatch readyLatch = new CountDownLatch(1);
    CountDownLatch messageLatch = new CountDownLatch(1);
    AtomicReference<String> receivedMessage = new AtomicReference<>();
    AtomicReference<Exception> clientFailure = new AtomicReference<>();

    Thread clientThread =
        new Thread(() -> {
          try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), port)) {
            socket.setSoTimeout(3_000);
            socket
                .getOutputStream()
                .write(
                    "GET /stream HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n"
                        .getBytes(StandardCharsets.UTF_8));
            socket.getOutputStream().flush();
            try (BufferedReader reader =
                new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))) {
              readyLatch.countDown();
              String line;
              while ((line = reader.readLine()) != null) {
                // Other tests' flush threads broadcast too; wait for this test's event.
                if (line.startsWith("data:") && line.contains("\"test\"")) {
                  receivedMessage.set(line.substring(5).trim());
                  messageLatch.countDown();
                  break;
                }
              }
            }
          } catch (Exception e) {
            clientFailure.set(e);
            readyLatch.countDown();
          }
        });
    clientThread.start();

    // Wait for client to connect
    assertTrue(readyLatch.await(2, TimeUnit.SECONDS));
    assertNull(clientFailure.get(), () -> "HTTP stream client failed: " + clientFailure.get());

    // Retry broadcast a few times to ensure subscriber has been registered
    String testData = "{\"test\":\"data\"}";
    for (int i = 0; i < 10; i++) {
      HotpathServer.broadcastEvent(testData);
      if (messageLatch.await(500, TimeUnit.MILLISECONDS)) {
        break;
      }
    }

    assertNull(clientFailure.get(), () -> "HTTP stream client failed: " + clientFailure.get());
    assertTrue(messageLatch.getCount() == 0, "Did not receive broadcast message in time");
    assertEquals(testData, receivedMessage.get());

    clientThread.interrupt();
    clientThread.join(1_000L);
    assertFalse(
        clientThread.isAlive(), "HTTP stream client should finish after receiving an event");
  }
}
