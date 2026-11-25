package net.technicpack.minecraftcore.mojang.version.builder.retrievers;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import net.technicpack.minecraftcore.MojangUtils;
import net.technicpack.minecraftcore.mojang.version.io.MinecraftVersionInfo;
import net.technicpack.utilslib.CryptoUtils;
import net.technicpack.utilslib.Utils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class HttpMinecraftVersionInfoRetrieverTest {
  private static final String KEY = "1.20.1";
  @TempDir Path directory;
  private Path target;
  private Path state;
  private HttpServer server;
  private String baseUrl;
  private volatile int status = 200;
  private volatile String body = version(2);
  private volatile String etag;
  private volatile String lastModified;
  private final AtomicReference<String> receivedEtag = new AtomicReference<>();
  private final AtomicReference<String> receivedModified = new AtomicReference<>();
  private final List<String> requests = new ArrayList<>();
  private volatile CountDownLatch entered;
  private volatile CountDownLatch release;

  @BeforeEach
  void startServer() throws Exception {
    target = directory.resolve("version.json");
    state = directory.resolve("version.json.http-cache.json");
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/",
        exchange -> {
          try {
            synchronized (requests) {
              requests.add(exchange.getRequestURI().toString());
            }
            receivedEtag.set(exchange.getRequestHeaders().getFirst("If-None-Match"));
            receivedModified.set(exchange.getRequestHeaders().getFirst("If-Modified-Since"));
            if (entered != null) {
              entered.countDown();
              try {
                if (!release.await(5, TimeUnit.SECONDS)) {
                  return;
                }
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
              }
            }
            if (etag != null) {
              exchange.getResponseHeaders().set("ETag", etag);
            }
            if (lastModified != null) {
              exchange.getResponseHeaders().set("Last-Modified", lastModified);
            }
            if (status == 302) {
              exchange.getResponseHeaders().set("Location", baseUrl + "redirected");
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, status == 304 ? -1 : bytes.length);
            if (status != 304) {
              exchange.getResponseBody().write(bytes);
            }
          } finally {
            exchange.close();
          }
        });
    server.start();
    baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
  }

  @AfterEach
  void stopServer() {
    if (release != null) {
      release.countDown();
    }
    server.stop(0);
  }

  @Test
  void refreshesOldMetadataAndPreservesUnknownFieldsAndProgress() throws Exception {
    save(version(1));
    etag = "\"revision-2\"";
    List<Float> progress = new ArrayList<>();
    new HttpMinecraftVersionInfoRetriever(
            baseUrl,
            (name, value) -> {
              assertEquals("version.json", name);
              progress.add(value);
            })
        .retrieveVersion(target.toFile(), KEY);
    assertRevision(2);
    assertTrue(json(target).getAsJsonObject("upstreamExtension").get("enabled").getAsBoolean());
    JsonObject record = json(state);
    assertEquals(baseUrl + KEY + "/" + KEY + ".json", record.get("url").getAsString());
    assertEquals(etag, record.get("etag").getAsString());
    assertEquals(CryptoUtils.getSHA256(target), record.get("sha256").getAsString());
    assertEquals(java.util.Arrays.asList(0F, 100F), progress);
    assertEquals(java.util.Collections.singletonList("/" + KEY + "/" + KEY + ".json"), requests);
  }

  @Test
  void etagPersistsAcrossInstancesAnd304DoesNotTouchMetadata() throws Exception {
    etag = "\"revision-2\"";
    lastModified = "Wed, 21 Oct 2015 07:28:00 GMT";
    retrieve();
    byte[] original = Files.readAllBytes(target);
    Files.setLastModifiedTime(target, FileTime.fromMillis(123456000));
    FileTime modified = Files.getLastModifiedTime(target);
    status = 304;
    retrieve();
    assertEquals(etag, receivedEtag.get());
    assertNull(receivedModified.get());
    assertArrayEquals(original, Files.readAllBytes(target));
    assertEquals(modified, Files.getLastModifiedTime(target));
    assertRevision(2);
    assertEquals(2, requests.size());
  }

  @Test
  void lastModifiedIsUsedAndLater200DropsAllOldValidators() throws Exception {
    lastModified = "Wed, 21 Oct 2015 07:28:00 GMT";
    retrieve();
    status = 304;
    retrieve();
    assertEquals(lastModified, receivedModified.get());
    assertNull(receivedEtag.get());
    status = 200;
    lastModified = null;
    retrieve();
    JsonObject record = json(state);
    assertTrue(!record.has("lastModified") || record.get("lastModified").isJsonNull());
    assertTrue(!record.has("etag") || record.get("etag").isJsonNull());
    retrieve();
    assertNull(receivedModified.get());
    assertNull(receivedEtag.get());
  }

  @ParameterizedTest
  @ValueSource(strings = {"modified", "truncated", "orphan", "malformed-record", "wrong-url"})
  void staleOrMalformedStateNeverSendsValidatorsAndCanBeRepaired(String damage) throws Exception {
    etag = "\"revision-2\"";
    retrieve();
    switch (damage) {
      case "modified":
        save(version(1));
        break;
      case "truncated":
        save("{");
        break;
      case "orphan":
        Files.delete(target);
        break;
      case "malformed-record":
        Files.write(state, "{".getBytes(StandardCharsets.UTF_8));
        break;
      case "wrong-url":
        JsonObject record = json(state);
        record.addProperty("url", baseUrl + "other");
        Files.write(state, record.toString().getBytes(StandardCharsets.UTF_8));
        break;
      default:
        fail(damage);
    }
    retrieve();
    assertNull(receivedEtag.get());
    assertNull(receivedModified.get());
    assertRevision(2);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "503",
        "404",
        "302",
        "malformed",
        "empty",
        "wrong-id",
        "inherits",
        "arguments",
        "mainClass"
      })
  void refreshFailurePreservesUsableCacheButNeverPublishesInvalidData(String failure)
      throws Exception {
    configureFailure(failure);
    save(version(1));
    byte[] original = Files.readAllBytes(target);
    retrieve();
    assertArrayEquals(original, Files.readAllBytes(target));
    assertRevision(1);
    assertFalse(Files.exists(state));
    Files.delete(target);
    IOException exception = assertThrows(IOException.class, this::retrieve);
    assertNotNull(exception.getCause());
    assertFalse(Files.exists(target));
    save("{}");
    assertThrows(IOException.class, this::retrieve);
    assertEquals("{}", text(target));
    assertEquals(3, requests.size());
  }

  @Test
  void fallbackLogsFailure() throws Exception {
    save(version(1));
    status = 503;
    List<LogRecord> records = new ArrayList<>();
    Handler handler =
        new Handler() {
          @Override
          public void publish(LogRecord record) {
            records.add(record);
          }

          @Override
          public void flush() {}

          @Override
          public void close() {}
        };
    Utils.getLogger().addHandler(handler);
    try {
      retrieve();
      assertTrue(
          records.stream()
              .anyMatch(record ->
                  record
                          .getMessage()
                          .equals(
                              "Unable to refresh Minecraft metadata for "
                                  + KEY
                                  + "; using cached metadata")
                      && record.getThrown() != null));
    } finally {
      Utils.getLogger().removeHandler(handler);
    }
  }

  @Test
  void unsolicited304CannotCreateMetadata() throws Exception {
    status = 304;
    assertThrows(IOException.class, this::retrieve);
    assertFalse(Files.exists(target));
    save("{");
    assertThrows(IOException.class, this::retrieve);
    assertEquals("{", text(target));
  }

  @Test
  void refusedConnectionUsesValidCache() throws Exception {
    save(version(1));
    int port;
    try (ServerSocket socket =
        new ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
      port = socket.getLocalPort();
    }
    new HttpMinecraftVersionInfoRetriever("http://127.0.0.1:" + port + "/", null, 200, 200)
        .retrieveVersion(target.toFile(), KEY);
    assertRevision(1);
  }

  @Test
  void boundedReadTimeoutUsesCache() throws Exception {
    save(version(1));
    entered = new CountDownLatch(1);
    release = new CountDownLatch(1);
    try {
      new HttpMinecraftVersionInfoRetriever(baseUrl, null, 200, 200)
          .retrieveVersion(target.toFile(), KEY);
      assertEquals(0, entered.getCount());
      assertRevision(1);
    } finally {
      release.countDown();
    }
  }

  @Test
  void alreadyInterruptedThreadDoesNotRequestOrPublish() throws Exception {
    save(version(1));
    byte[] original = Files.readAllBytes(target);
    try {
      Thread.currentThread().interrupt();
      assertThrows(InterruptedException.class, this::retrieve);
    } finally {
      Thread.interrupted();
    }
    assertTrue(requests.isEmpty());
    assertArrayEquals(original, Files.readAllBytes(target));
    assertFalse(Files.exists(state));
  }

  @Test
  void interruptDuringBlockedRequestNeverReturnsCachedSuccess() throws Exception {
    save(version(1));
    byte[] original = Files.readAllBytes(target);
    entered = new CountDownLatch(1);
    release = new CountDownLatch(1);
    CountDownLatch done = new CountDownLatch(1);
    AtomicReference<Throwable> result = new AtomicReference<>();
    Thread worker =
        new Thread(() -> {
          try {
            new HttpMinecraftVersionInfoRetriever(baseUrl, null, 1000, 1000)
                .retrieveVersion(target.toFile(), KEY);
          } catch (Throwable e) {
            result.set(e);
          } finally {
            Thread.interrupted();
            done.countDown();
          }
        });
    worker.start();
    try {
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      worker.interrupt();
      assertTrue(done.await(5, TimeUnit.SECONDS));
      assertInstanceOf(InterruptedException.class, result.get());
      assertArrayEquals(original, Files.readAllBytes(target));
      assertFalse(Files.exists(state));
    } finally {
      worker.interrupt();
      release.countDown();
      worker.join(5000);
    }
  }

  @Test
  void statePublicationFailureKeepsNewMetadata() throws Exception {
    Files.createDirectory(state);
    Files.write(state.resolve("keep"), new byte[] {1});
    retrieve();
    assertRevision(2);
    assertTrue(Files.isDirectory(state));
  }

  @Test
  void metadataPublicationFailurePreservesExactOldBytes() throws Exception {
    save(version(1));
    byte[] original = Files.readAllBytes(target);
    Path temporary = directory.resolve("version.json.tmp");
    Files.createDirectory(temporary);
    Files.write(temporary.resolve("keep"), new byte[] {1});
    retrieve();
    assertArrayEquals(original, Files.readAllBytes(target));
    assertFalse(Files.exists(state));
  }

  @Test
  void classifierUsesExplicitIdentityBeforeOldProvenance() throws Exception {
    HttpMinecraftVersionInfoRetriever retriever =
        new HttpMinecraftVersionInfoRetriever(baseUrl, null);
    assertTrue(retriever.isManagedVersion(target.toFile(), KEY));
    save(version(1));
    assertTrue(retriever.isManagedVersion(target.toFile(), KEY));
    retrieve();
    save(version(1).replace(KEY, "custom"));
    assertFalse(retriever.isManagedVersion(target.toFile(), KEY));
    save(version(1).replace("\"downloads\":{}", "\"downloads\":{},\"inheritsFrom\":\"parent\""));
    assertFalse(retriever.isManagedVersion(target.toFile(), KEY));
    save("{\"id\":{}}");
    assertTrue(retriever.isManagedVersion(target.toFile(), KEY));
    save("{");
    assertTrue(retriever.isManagedVersion(target.toFile(), KEY));
    Files.delete(state);
    assertFalse(retriever.isManagedVersion(target.toFile(), KEY));
    save("{}");
    assertFalse(retriever.isManagedVersion(target.toFile(), KEY));
    assertTrue(requests.size() == 1);
  }

  private void configureFailure(String failure) {
    switch (failure) {
      case "503":
        status = 503;
        break;
      case "404":
        status = 404;
        break;
      case "302":
        status = 302;
        break;
      case "malformed":
        body = "{";
        break;
      case "empty":
        body = "{}";
        break;
      case "wrong-id":
        body = version(2).replace(KEY, "other");
        break;
      case "inherits":
        body =
            version(2).replace("\"downloads\":{}", "\"downloads\":{},\"inheritsFrom\":\"parent\"");
        break;
      case "arguments":
        body = version(2).replace("\"minecraftArguments\":\"--demo\",", "");
        break;
      case "mainClass":
        body = version(2).replace("example.Main", "");
        break;
      default:
        fail(failure);
    }
  }

  private void retrieve() throws Exception {
    new HttpMinecraftVersionInfoRetriever(baseUrl, null).retrieveVersion(target.toFile(), KEY);
  }

  private void save(String value) throws IOException {
    Files.write(target, value.getBytes(StandardCharsets.UTF_8));
  }

  private static String text(Path path) throws IOException {
    return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
  }

  private static JsonObject json(Path path) throws IOException {
    return MojangUtils.getGson().fromJson(text(path), JsonObject.class);
  }

  private void assertRevision(int revision) throws IOException {
    MinecraftVersionInfo parsed =
        MojangUtils.getGson().fromJson(text(target), MinecraftVersionInfo.class);
    assertEquals(KEY, parsed.getId());
    assertEquals(1, parsed.getLibraries().size());
    assertEquals(
        "example:base:" + revision,
        json(target)
            .getAsJsonArray("libraries")
            .get(0)
            .getAsJsonObject()
            .get("name")
            .getAsString());
  }

  private static String version(int revision) {
    return "{\"id\":\""
        + KEY
        + "\",\"mainClass\":\"example.Main\","
        + "\"minecraftArguments\":\"--demo\",\"libraries\":[{\"name\":\"example:base:"
        + revision
        + "\"}],\"downloads\":{},\"upstreamExtension\":{\"enabled\":true}}";
  }
}
