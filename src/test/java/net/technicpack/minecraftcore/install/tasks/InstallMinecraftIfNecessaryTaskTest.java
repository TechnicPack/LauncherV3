package net.technicpack.minecraftcore.install.tasks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import net.technicpack.launcher.io.LauncherFileSystem;
import net.technicpack.launchercore.exception.DownloadException;
import net.technicpack.launchercore.install.InstallTasksQueue;
import net.technicpack.launchercore.modpacks.InstalledPack;
import net.technicpack.launchercore.modpacks.ModpackModel;
import net.technicpack.minecraftcore.MojangUtils;
import net.technicpack.minecraftcore.mojang.version.IMinecraftVersionInfo;
import net.technicpack.minecraftcore.mojang.version.io.MinecraftVersionInfo;
import net.technicpack.utilslib.CryptoUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class InstallMinecraftIfNecessaryTaskTest {
  @TempDir Path tempDir;

  @Test
  void rejectsSymbolicLinkOriginalJarBeforeDownloadingOrCopying() throws Exception {
    LauncherFileSystem fileSystem = new LauncherFileSystem(tempDir.resolve("launcher"));
    ModpackModel pack =
        new ModpackModel(
            new InstalledPack("Test Pack", "1.0", InstalledPack.MODPACKS_DIR + "Test Pack"),
            null,
            null,
            fileSystem);
    pack.initDirectories();

    Path outside = Files.writeString(tempDir.resolve("outside.jar"), "keep");
    Path link = fileSystem.getCacheDirectory().resolve("minecraft_1.20.1.jar");
    try {
      Files.createSymbolicLink(link, outside);
    } catch (UnsupportedOperationException | FileSystemException unavailable) {
      assumeTrue(false, "Symbolic links unavailable: " + unavailable);
    }

    byte[] payload = "client-jar-bytes".getBytes(StandardCharsets.UTF_8);
    Path payloadFile = Files.write(tempDir.resolve("payload.jar"), payload);
    String sha1 = CryptoUtils.getSHA1(payloadFile);

    AtomicInteger requests = new AtomicInteger();
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/client.jar",
        exchange -> {
          requests.incrementAndGet();
          exchange.sendResponseHeaders(200, payload.length);
          try (OutputStream out = exchange.getResponseBody()) {
            out.write(payload);
          }
        });
    server.start();
    try {
      String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/client.jar";
      IMinecraftVersionInfo version =
          MojangUtils.getGson()
              .fromJson(
                  "{"
                      + "\"id\":\"1.20.1\","
                      + "\"type\":\"release\","
                      + "\"mainClass\":\"net.minecraft.client.main.Main\","
                      + "\"arguments\":{},"
                      + "\"libraries\":[],"
                      + "\"downloads\":{"
                      + "\"client\":{"
                      + "\"sha1\":\""
                      + sha1
                      + "\","
                      + "\"size\":"
                      + payload.length
                      + ","
                      + "\"url\":\""
                      + url
                      + "\""
                      + "}"
                      + "}"
                      + "}",
                  MinecraftVersionInfo.class);

      InstallTasksQueue<IMinecraftVersionInfo> queue = new InstallTasksQueue<>(null);
      queue.setMetadata(version);

      InstallMinecraftIfNecessaryTask task = new InstallMinecraftIfNecessaryTask(pack, link, false);

      IOException thrown = assertThrows(IOException.class, () -> task.runTask(queue));
      assertFalse(thrown instanceof DownloadException);
      assertTrue(thrown.getMessage().contains("symbolic link"));
      assertEquals(0, requests.get());
      assertTrue(Files.isSymbolicLink(link));
      assertEquals("keep", Files.readString(outside));
    } finally {
      server.stop(0);
    }
  }
}
