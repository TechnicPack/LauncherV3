package net.technicpack.solder.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import net.technicpack.rest.RestfulAPIException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class HttpSolderApiTest {
  private final ExecutorService clients = Executors.newFixedThreadPool(2);
  private final ExecutorService handlers = Executors.newCachedThreadPool();

  @AfterEach
  void stopExecutors() throws Exception {
    clients.shutdownNow();
    handlers.shutdownNow();
    assertTrue(clients.awaitTermination(2, TimeUnit.SECONDS));
    assertTrue(handlers.awaitTermination(2, TimeUnit.SECONDS));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void blockedRootDoesNotDelayAnotherRootAndRetriesAfterFailure(boolean cached) throws Exception {
    AtomicInteger healthyRequests = new AtomicInteger();
    AtomicInteger slowRequests = new AtomicInteger();
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    HttpServer server =
        publicCatalogServer(exchange -> {
          healthyRequests.incrementAndGet();
          respond(exchange, 200, "{\"mirror_url\":\"https://healthy.example/\"}");
        });
    server.createContext(
        "/slow/modpack",
        exchange -> {
          if (slowRequests.incrementAndGet() == 1) {
            entered.countDown();
            awaitRelease(release);
            respond(exchange, 503, "{}");
          } else {
            respond(exchange, 200, "{\"mirror_url\":\"https://recovered.example/\"}");
          }
        });
    try {
      HttpSolderApi api = new HttpSolderApi(slug -> null);
      String base = "http://127.0.0.1:" + server.getAddress().getPort();
      if (cached) {
        assertEquals("https://healthy.example/", api.getMirrorUrl(base + "/api/"));
      }
      var slow = clients.submit(() -> api.getMirrorUrl(base + "/slow/"));
      assertTrue(entered.await(2, TimeUnit.SECONDS));
      var healthy = clients.submit(() -> api.getMirrorUrl(base + "/api/"));

      assertEquals("https://healthy.example/", healthy.get(2, TimeUnit.SECONDS));
      assertEquals(1L, release.getCount());
      assertFalse(slow.isDone());
      assertEquals(1, healthyRequests.get());

      release.countDown();
      ExecutionException failure =
          assertThrows(ExecutionException.class, () -> slow.get(2, TimeUnit.SECONDS));
      assertInstanceOf(RestfulAPIException.class, failure.getCause());
      assertEquals("https://recovered.example/", api.getMirrorUrl(base + "/slow/"));
      assertEquals("https://recovered.example/", api.getMirrorUrl(base + "/slow/"));
      assertEquals("https://healthy.example/", api.getMirrorUrl(base + "/api/"));
      assertEquals(2, slowRequests.get());
      assertEquals(1, healthyRequests.get());
    } finally {
      release.countDown();
      server.stop(0);
    }
  }

  @Test
  void concurrentLookupsOfOneRootShareSuccessfulResponse() throws Exception {
    AtomicInteger requests = new AtomicInteger();
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    CountDownLatch secondStarted = new CountDownLatch(1);
    HttpServer server =
        publicCatalogServer(exchange -> {
          requests.incrementAndGet();
          entered.countDown();
          awaitRelease(release);
          respond(exchange, 200, "{\"mirror_url\":\"https://mirror.example/\"}");
        });
    try {
      HttpSolderApi api = new HttpSolderApi(slug -> null);
      String root = "http://127.0.0.1:" + server.getAddress().getPort() + "/api/";
      var first = clients.submit(() -> api.getMirrorUrl(root));
      assertTrue(entered.await(2, TimeUnit.SECONDS));
      var second =
          clients.submit(() -> {
            secondStarted.countDown();
            return api.getMirrorUrl(root);
          });
      assertTrue(secondStarted.await(2, TimeUnit.SECONDS));
      release.countDown();

      assertEquals("https://mirror.example/", first.get(2, TimeUnit.SECONDS));
      assertEquals("https://mirror.example/", second.get(2, TimeUnit.SECONDS));
      assertEquals("https://mirror.example/", api.getMirrorUrl(root));
      assertEquals(1, requests.get());
    } finally {
      release.countDown();
      server.stop(0);
    }
  }

  @Test
  void successfulMissingMirrorIsCachedAsNull() throws Exception {
    AtomicInteger requests = new AtomicInteger();
    HttpServer server =
        publicCatalogServer(exchange -> {
          requests.incrementAndGet();
          respond(exchange, 200, "{}");
        });
    try {
      HttpSolderApi api = new HttpSolderApi(slug -> null);
      String root = "http://127.0.0.1:" + server.getAddress().getPort() + "/api/";
      assertNull(api.getMirrorUrl(root));
      assertNull(api.getMirrorUrl(root));
      assertEquals(1, requests.get());
    } finally {
      server.stop(0);
    }
  }

  @Test
  void publicPacksUrlNeverContainsClientId() {
    String url = HttpSolderApi.buildPublicPacksUrl("https://solder.example.com/api/");
    assertEquals("https://solder.example.com/api/modpack?include=full", url);
    assertFalse(url.contains("cid"), "pack list URL must not contain a cid parameter, was: " + url);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{}",
        "{\"modpacks\":null}",
        "{\"modpacks\":{\"test-pack\":null}}",
        "{\"modpacks\":{\"test-pack\":{\"builds\":[]}}}",
        "{\"modpacks\":{\"test-pack\":{\"name\":\"other-pack\",\"builds\":[]}}}",
        "{\"modpacks\":{\" \":{\"name\":\" \",\"builds\":[]}}}",
        "{\"modpacks\":{\"test-pack\":{\"name\":\"test-pack\"}}}",
        "{\"modpacks\":{\"test-pack\":{\"name\":\"test-pack\",\"builds\":[null]}}}",
        "{\"modpacks\":{\"test-pack\":{\"name\":\"test-pack\",\"builds\":[\" \"]}}}"
      })
  void discoveryRejectsMalformedCatalogsAndMismatchedMapKeys(String json) throws Exception {
    HttpServer server = publicCatalogServer(json);
    try {
      HttpSolderApi api = new HttpSolderApi(slug -> null);
      String root = "http://127.0.0.1:" + server.getAddress().getPort() + "/api/";
      assertThrows(RestfulAPIException.class, () -> api.getPublicSolderPacks(root));
    } finally {
      server.stop(0);
    }
  }

  @Test
  void discoveryAcceptsEmptyBuildAndPublicCatalogs() throws Exception {
    HttpServer server =
        publicCatalogServer(
            "{\"mirror_url\":\"https://mirror.example/\","
                + "\"modpacks\":{\"test-pack\":{\"name\":\"test-pack\",\"builds\":[]}}}");
    try {
      HttpSolderApi api = new HttpSolderApi(slug -> null);
      var packs =
          api.getPublicSolderPacks("http://127.0.0.1:" + server.getAddress().getPort() + "/api/");
      assertEquals(List.of("test-pack"), packs.stream().map(info -> info.getName()).toList());
      assertEquals(List.of(), packs.iterator().next().getBuilds());
    } finally {
      server.stop(0);
    }

    HttpServer empty = publicCatalogServer("{\"modpacks\":{}}");
    try {
      assertEquals(
          List.of(),
          new HttpSolderApi(slug -> null)
              .getPublicSolderPacks("http://127.0.0.1:" + empty.getAddress().getPort() + "/api/"));
    } finally {
      empty.stop(0);
    }
  }

  private HttpServer publicCatalogServer(String json) throws Exception {
    return publicCatalogServer(exchange -> respond(exchange, 200, json));
  }

  private HttpServer publicCatalogServer(HttpHandler handler) throws Exception {
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.setExecutor(handlers);
    server.createContext("/api/modpack", handler);
    server.start();
    return server;
  }

  private static void respond(HttpExchange exchange, int status, String json) throws IOException {
    try (exchange) {
      byte[] response = json.getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().set("Content-Type", "application/json");
      exchange.sendResponseHeaders(status, response.length);
      exchange.getResponseBody().write(response);
    }
  }

  private static void awaitRelease(CountDownLatch release) throws IOException {
    try {
      if (!release.await(10, TimeUnit.SECONDS)) {
        throw new IOException("Timed out waiting for test to release Solder response");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException(e);
    }
  }
}
