package net.technicpack.launcher.launch;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParseException;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import net.technicpack.minecraftcore.mojang.version.IMinecraftVersionInfo;
import net.technicpack.minecraftcore.mojang.version.MinecraftVersionInfoBuilder;
import net.technicpack.minecraftcore.mojang.version.io.Library;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class InstallerMetadataRefreshTest {
  private static final String KEY = "1.20.1";

  @TempDir Path temp;
  private Path bin;
  private HttpServer server;
  private String baseUrl;
  private final List<String> requests = Collections.synchronizedList(new ArrayList<>());

  @BeforeEach
  void startServer() throws Exception {
    bin = Files.createDirectory(temp.resolve("bin"));
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/",
        exchange -> {
          try (exchange) {
            requests.add(exchange.getRequestURI().getPath());
            if (!exchange.getRequestURI().getPath().equals("/" + KEY + "/" + KEY + ".json")) {
              exchange.sendResponseHeaders(404, -1);
              return;
            }
            byte[] body = vanilla(2).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
          }
        });
    server.start();
    baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
  }

  @AfterEach
  void stopServer() {
    if (server != null) server.stop(0);
  }

  @ParameterizedTest
  @ValueSource(strings = {"missing", "[]", "not-json"})
  void olderUntrackedVanillaRootRefreshesWithoutReinstall(String manifest) throws Exception {
    MinecraftVersionInfoBuilder builder = builder();
    write("version.json", vanilla(1));
    if (!manifest.equals("missing")) write("extractedFiles.json", manifest);

    assertEquals(
        Collections.singletonList("example:base:2"), libraries(builder.buildVersionFromKey(KEY)));
    assertEquals(Collections.singletonList("/" + KEY + "/" + KEY + ".json"), requests);
    assertTrue(Files.exists(bin.resolve("version.json.http-cache.json")));
  }

  @Test
  void customRootRemainsUnchangedWhileVanillaParentRefreshes() throws Exception {
    byte[] root = write("version.json", custom("loader", KEY));
    write(KEY + ".json", vanilla(1));

    List<String> libraries = libraries(builder().buildVersionFromKey(KEY));

    assertTrue(libraries.contains("example:loader:1"));
    assertTrue(libraries.contains("example:base:2"));
    assertFalse(libraries.contains("example:base:1"));
    assertArrayEquals(root, Files.readAllBytes(bin.resolve("version.json")));
    assertEquals(1, requests.size());
  }

  @ParameterizedTest
  @ValueSource(strings = {"[\"bin/version.json\"]", "{\"bin/version.json\":\"old-hash\"}"})
  void manifestOwnedVanillaRootOverridesObsoleteHttpOwnership(String manifest) throws Exception {
    MinecraftVersionInfoBuilder builder = builder();
    byte[] root = write("version.json", vanilla(1));
    write("extractedFiles.json", manifest);
    writeHttpRecord("version.json", KEY);

    assertEquals(
        Collections.singletonList("example:base:1"), libraries(builder.buildVersionFromKey(KEY)));
    assertArrayEquals(root, Files.readAllBytes(bin.resolve("version.json")));
    assertTrue(requests.isEmpty());
  }

  @Test
  void embeddedVanillaRootIsAuthoritativeEvenWhenBuilderPredatesExtraction() throws Exception {
    MinecraftVersionInfoBuilder builder = builder();
    write("version.json", vanilla(2));
    writeHttpRecord("version.json", KEY);
    archive("version.json", vanilla(1));

    assertEquals(
        Collections.singletonList("example:base:1"), libraries(builder.buildVersionFromKey(KEY)));
    assertArrayEquals(
        vanilla(1).getBytes(StandardCharsets.UTF_8),
        Files.readAllBytes(bin.resolve("version.json")));
    assertTrue(requests.isEmpty());
  }

  @Test
  void archiveWithoutVersionEntryStillFetchesMissingRoot() throws Exception {
    archive("readme.txt", "Legacy pack without version metadata");

    assertEquals(
        Collections.singletonList("example:base:2"), libraries(builder().buildVersionFromKey(KEY)));
    assertEquals(1, requests.size());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void explicitlyCustomRootOverridesStaleHttpRecord(boolean inherits) throws Exception {
    byte[] root =
        write(
            "version.json", inherits ? custom(KEY, KEY) : standalone("custom", "example:loader:1"));
    writeHttpRecord("version.json", KEY);
    if (inherits) write(KEY + ".json", vanilla(1));

    List<String> libraries = libraries(builder().buildVersionFromKey(KEY));

    assertTrue(libraries.contains("example:loader:1"));
    assertArrayEquals(root, Files.readAllBytes(bin.resolve("version.json")));
    assertEquals(inherits ? 1 : 0, requests.size());
    assertFalse(Files.exists(bin.resolve("custom.json")));
  }

  @Test
  void malformedUntrackedRootIsNotOverwritten() throws Exception {
    byte[] root = write("version.json", "{broken");

    assertThrows(JsonParseException.class, () -> builder().buildVersionFromKey(KEY));
    assertArrayEquals(root, Files.readAllBytes(bin.resolve("version.json")));
    assertTrue(requests.isEmpty());
  }

  @Test
  void damagedPreviouslyManagedRootIsRepaired() throws Exception {
    write("version.json", "{broken");
    writeHttpRecord("version.json", KEY);

    assertEquals(
        Collections.singletonList("example:base:2"), libraries(builder().buildVersionFromKey(KEY)));
    assertEquals(1, requests.size());
  }

  @Test
  void damagedRootWithUnrelatedHttpRecordIsNotOverwritten() throws Exception {
    byte[] root = write("version.json", "{broken");
    writeHttpRecord("version.json", "another-version");

    assertThrows(JsonParseException.class, () -> builder().buildVersionFromKey(KEY));
    assertArrayEquals(root, Files.readAllBytes(bin.resolve("version.json")));
    assertTrue(requests.isEmpty());
  }

  @ParameterizedTest
  @ValueSource(strings = {"[\"bin/1.20.1.json\"]", "{\"bin/1.20.1.json\":\"old-hash\"}"})
  void positivelyRecordedInheritedFileRemainsLocal(String manifest) throws Exception {
    write("version.json", custom("loader", KEY));
    byte[] parent = write(KEY + ".json", vanilla(1));
    write("extractedFiles.json", manifest);
    writeHttpRecord(KEY + ".json", KEY);

    List<String> libraries = libraries(builder().buildVersionFromKey(KEY));

    assertTrue(libraries.contains("example:base:1"));
    assertTrue(libraries.contains("example:loader:1"));
    assertArrayEquals(parent, Files.readAllBytes(bin.resolve(KEY + ".json")));
    assertTrue(requests.isEmpty());
  }

  @Test
  void inheritedCustomLayerRemainsLocalWhileItsVanillaParentRefreshes() throws Exception {
    write("version.json", custom("loader", "layer"));
    byte[] layer = write("layer.json", custom("layer", KEY));
    write(KEY + ".json", vanilla(1));
    writeHttpRecord("layer.json", "layer");

    assertTrue(libraries(builder().buildVersionFromKey(KEY)).contains("example:base:2"));
    assertArrayEquals(layer, Files.readAllBytes(bin.resolve("layer.json")));
    assertEquals(Collections.singletonList("/" + KEY + "/" + KEY + ".json"), requests);
  }

  private MinecraftVersionInfoBuilder builder() {
    return Installer.createVersionBuilder(
        bin.toFile(), null, new ImmutableInstallerPlanner.InstallExecutionContext(), baseUrl);
  }

  private byte[] write(String filename, String contents) throws Exception {
    byte[] bytes = contents.getBytes(StandardCharsets.UTF_8);
    Files.write(bin.resolve(filename), bytes);
    return bytes;
  }

  private void writeHttpRecord(String filename, String key) throws Exception {
    write(
        filename + ".http-cache.json",
        "{\"url\":\""
            + baseUrl
            + key
            + "/"
            + key
            + ".json\",\"etag\":\"obsolete\",\"sha256\":\"obsolete\"}");
  }

  private void archive(String entry, String content) throws Exception {
    try (ZipOutputStream zip =
        new ZipOutputStream(Files.newOutputStream(bin.resolve("modpack.jar")))) {
      zip.putNextEntry(new ZipEntry(entry));
      zip.write(content.getBytes(StandardCharsets.UTF_8));
      zip.closeEntry();
    }
  }

  private static List<String> libraries(IMinecraftVersionInfo version) {
    return version.getLibraries().stream().map(Library::getName).collect(Collectors.toList());
  }

  private static String vanilla(int revision) {
    return standalone(KEY, "example:base:" + revision);
  }

  private static String standalone(String id, String library) {
    return "{\"id\":\""
        + id
        + "\",\"mainClass\":\"example.Main\",\"minecraftArguments\":\"--demo\","
        + "\"libraries\":[{\"name\":\""
        + library
        + "\"}],\"downloads\":{}}";
  }

  private static String custom(String id, String parent) {
    return "{\"id\":\""
        + id
        + "\",\"inheritsFrom\":\""
        + parent
        + "\",\"mainClass\":\"example.Loader\","
        + "\"minecraftArguments\":\"--demo\",\"libraries\":[{\"name\":\"example:loader:1\"}]}";
  }
}
