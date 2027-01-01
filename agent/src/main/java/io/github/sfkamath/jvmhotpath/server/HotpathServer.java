package io.github.sfkamath.jvmhotpath.server;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.logging.Level;
import java.util.logging.Logger;

public final class HotpathServer {
  private static final Logger LOGGER = Logger.getLogger(HotpathServer.class.getName());
  private static volatile HttpServer server;
  private static ExecutorService workers;
  private static final CopyOnWriteArrayList<BlockingQueue<String>> SUBSCRIBERS =
      new CopyOnWriteArrayList<>();
  // Private monitor: serializes start/stop without exposing the class object's intrinsic
  // lock to untrusted caller code (SpotBugs USO_UNSAFE_STATIC_METHOD_SYNCHRONIZATION).
  private static final Object LOCK = new Object();

  public static void start(int port) {
    synchronized (LOCK) {
      if (server != null) {
        return;
      }
      try {
        // Loopback only: the live report carries the application's source and execution counts.
        HttpServer created =
            HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
        ExecutorService pool =
            Executors.newCachedThreadPool(r -> {
              Thread t = new Thread(r);
              t.setDaemon(true);
              t.setName("Hotpath-Server-Worker");
              return t;
            });
        created.setExecutor(pool);

        created.createContext(
            "/stream",
            exchange -> {
              exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
              exchange.getResponseHeaders().add("Cache-Control", "no-cache");
              exchange.getResponseHeaders().add("Connection", "keep-alive");
              exchange.getResponseHeaders().add("Access-Control-Allow-Origin", "*");
              exchange.sendResponseHeaders(200, 0);

              OutputStream os = exchange.getResponseBody();
              BlockingQueue<String> queue = new LinkedBlockingQueue<>(1000);
              // An SSE comment, ignored by browsers: once it arrives, no later event is missed.
              queue.add(": subscribed\n\n");
              SUBSCRIBERS.add(queue);

              try {
                while (true) {
                  String data = queue.take(); // blocks until event
                  os.write(data.getBytes(StandardCharsets.UTF_8));
                  os.flush();
                }
              } catch (Exception e) {
                // Connection closed or interrupted
              } finally {
                SUBSCRIBERS.remove(queue);
                exchange.close();
              }
            });

        startFromDaemonThread(created);
        server = created;
        workers = pool;
        int boundPort = server.getAddress().getPort();
        LOGGER.info("Hotpath HTTP Server started on port " + boundPort);

        if (port == 0) {
          Files.writeString(Path.of(".hotpath-port"), String.valueOf(boundPort));
        }
      } catch (IOException e) {
        LOGGER.warning("Failed to start Hotpath HTTP Server: " + e.getMessage());
      }
    }
  }

  /**
   * Starts the server so that it never keeps the JVM alive. The JDK's dispatcher thread inherits
   * the daemon status of the thread that calls {@code start()}, and offers no way to set it, so the
   * call is made from a daemon thread. Pinning the JVM is solely the keep-alive option's job.
   */
  private static void startFromDaemonThread(HttpServer created) throws IOException {
    FutureTask<Void> startup = new FutureTask<>(created::start, null);
    Thread bootstrap = new Thread(startup, "Hotpath-Server-Bootstrap");
    bootstrap.setDaemon(true);
    bootstrap.start();
    // Waits out an interrupt: abandoning a start in progress would race the cleanup against it.
    boolean interrupted = false;
    try {
      while (true) {
        try {
          startup.get();
          return;
        } catch (InterruptedException e) {
          interrupted = true;
        }
      }
    } catch (ExecutionException e) {
      created.stop(0);
      throw new IOException("Server did not start: " + e.getCause(), e);
    } finally {
      if (interrupted) {
        Thread.currentThread().interrupt();
      }
    }
  }

  public static int getPort() {
    return server != null ? server.getAddress().getPort() : -1;
  }

  public static void broadcastEvent(String json) {
    if (SUBSCRIBERS.isEmpty()) {
      return;
    }
    String event = "data: " + json + "\n\n";
    for (BlockingQueue<String> q : SUBSCRIBERS) {
      if (!q.offer(event)) {
        LOGGER.warning("Subscriber queue is full, dropping event");
      }
    }
  }

  public static void stop() {
    synchronized (LOCK) {
      if (server != null) {
        server.stop(0);
        server = null;
        // Stream handlers block on their queues; only an interrupt releases them.
        workers.shutdownNow();
        workers = null;
        SUBSCRIBERS.clear();
        try {
          Files.deleteIfExists(Path.of(".hotpath-port"));
        } catch (IOException e) {
          LOGGER.log(Level.FINE, "Could not remove the ephemeral port file", e);
        }
      }
    }
  }

  private HotpathServer() {}
}
