package net.technicpack.launchercore.install.plan.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import net.technicpack.launchercore.exception.DownloadException;
import net.technicpack.launchercore.install.plan.NodeProgressReporter;
import net.technicpack.launchercore.install.verifiers.SHA256FileVerifier;
import net.technicpack.launchercore.progress.CurrentItemMode;
import net.technicpack.utilslib.CryptoUtils;
import org.apache.commons.compress.compressors.CompressorOutputStream;
import org.apache.commons.compress.compressors.CompressorStreamFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DownloadFilePlanActionTest {
  @TempDir Path tempDir;

  @Test
  void rejectsSymbolicLinkDestinationBeforeDownloading() throws Exception {
    Path outside = Files.writeString(tempDir.resolve("outside.bin"), "keep");
    Path link = tempDir.resolve("asset.bin");
    try {
      Files.createSymbolicLink(link, outside);
    } catch (UnsupportedOperationException | FileSystemException unavailable) {
      assumeTrue(false, "Symbolic links unavailable: " + unavailable);
    }

    AtomicInteger requests = new AtomicInteger();
    HttpServer server = startStubServer(requests);
    try {
      String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/asset.bin";
      DownloadFilePlanAction<Void> action =
          new DownloadFilePlanAction<>(url, link.toFile(), null, "a");

      DownloadException thrown =
          assertThrows(DownloadException.class, () -> action.execute(null, NOOP_REPORTER));
      assertNull(thrown.getCause());
      assertTrue(thrown.getMessage().contains("symbolic link"));
      assertEquals(0, requests.get());
      assertTrue(Files.isSymbolicLink(link));
      assertEquals("keep", Files.readString(outside));
    } finally {
      server.stop(0);
    }
  }

  @Test
  void rejectsSymbolicLinkTempDestinationWhenDecompressing() throws Exception {
    Path outside = Files.writeString(tempDir.resolve("outside-temp.bin"), "keep");
    Path target = tempDir.resolve("asset.bin");
    Path tempLink = tempDir.resolve("asset.bin.temp");
    try {
      Files.createSymbolicLink(tempLink, outside);
    } catch (UnsupportedOperationException | FileSystemException unavailable) {
      assumeTrue(false, "Symbolic links unavailable: " + unavailable);
    }

    AtomicInteger requests = new AtomicInteger();
    HttpServer server = startStubServer(requests);
    try {
      String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/asset.bin.zst";
      DownloadFilePlanAction<Void> action =
          new DownloadFilePlanAction<Void>(url, target.toFile(), null, "a")
              .withDecompressor(CompressorStreamFactory.ZSTANDARD);

      DownloadException thrown =
          assertThrows(DownloadException.class, () -> action.execute(null, NOOP_REPORTER));
      assertNull(thrown.getCause());
      assertTrue(thrown.getMessage().contains("symbolic link"));
      assertEquals(0, requests.get());
      assertTrue(Files.isSymbolicLink(tempLink));
      assertEquals("keep", Files.readString(outside));
    } finally {
      server.stop(0);
    }
  }

  @Test
  void decompressesVerifiedResourceViaStagedMoveAndCleansTempFile() throws Exception {
    byte[] raw = "decompressed launcher asset".getBytes(StandardCharsets.UTF_8);
    Path reference = Files.write(tempDir.resolve("ref.bin"), raw);
    String sha256 = CryptoUtils.getSHA256(reference);

    ByteArrayOutputStream compressed = new ByteArrayOutputStream();
    try (CompressorOutputStream<?> out =
        new CompressorStreamFactory()
            .createCompressorOutputStream(CompressorStreamFactory.ZSTANDARD, compressed)) {
      out.write(raw);
    }
    byte[] body = compressed.toByteArray();

    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/asset.bin.zst",
        exchange -> {
          exchange.sendResponseHeaders(200, body.length);
          try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
          }
        });
    server.start();
    try {
      Path target = tempDir.resolve("asset.bin");
      String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/asset.bin.zst";
      DownloadFilePlanAction<Void> action =
          new DownloadFilePlanAction<Void>(
                  url, target.toFile(), new SHA256FileVerifier(sha256), "asset")
              .withDecompressor(CompressorStreamFactory.ZSTANDARD);

      action.execute(null, NOOP_REPORTER);

      assertEquals("decompressed launcher asset", Files.readString(target));
      assertTrue(Files.notExists(tempDir.resolve("asset.bin.temp")));
    } finally {
      server.stop(0);
    }
  }

  private static HttpServer startStubServer(AtomicInteger requests) throws Exception {
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/",
        exchange -> {
          requests.incrementAndGet();
          byte[] body = "overwritten".getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(200, body.length);
          try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
          }
        });
    server.start();
    return server;
  }

  private static final NodeProgressReporter NOOP_REPORTER =
      new NodeProgressReporter() {
        @Override
        public void updateNodeProgress(float percent) {}

        @Override
        public void updateCurrentItem(String label, CurrentItemMode mode, Float percent) {}
      };

  @Test
  void prefixesRawFileNamesWithDownloading() {
    assertEquals(
        "Downloading modpack.zip", DownloadFilePlanAction.formatProgressLabel("modpack.zip"));
  }

  @Test
  void preservesExistingActionLabels() {
    assertEquals(
        "Extracting libraries.zip...",
        DownloadFilePlanAction.formatProgressLabel("Extracting libraries.zip..."));
    assertEquals(
        "Download failed, retries remaining: 2",
        DownloadFilePlanAction.formatProgressLabel("Download failed, retries remaining: 2"));
    assertEquals(
        "Downloading Launcher Asset: discover.json",
        DownloadFilePlanAction.formatProgressLabel("Downloading Launcher Asset: discover.json"));
  }

  @Test
  void prefixesLauncherUpdateLabel() {
    assertEquals(
        "Downloading Launcher Update",
        DownloadFilePlanAction.formatProgressLabel("Launcher Update"));
  }

  @Test
  void usesTaskDescriptionVerbatimWhenConfiguredForPlannedLabels() {
    assertEquals(
        "Launcher Update",
        DownloadFilePlanAction.buildProgressLabel("temp.jar", "Launcher Update", true));
    assertEquals(
        "Launcher Asset: discover.json",
        DownloadFilePlanAction.buildProgressLabel(
            "discover.json", "Launcher Asset: discover.json", true));
    assertEquals(
        "Downloading temp.jar", DownloadFilePlanAction.buildProgressLabel("temp.jar", "   ", true));
  }
}
