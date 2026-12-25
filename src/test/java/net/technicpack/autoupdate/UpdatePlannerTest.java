package net.technicpack.autoupdate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.google.gson.Gson;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import net.technicpack.autoupdate.io.StreamVersion;
import net.technicpack.launcher.io.LauncherFileSystem;
import net.technicpack.launchercore.exception.DownloadException;
import net.technicpack.launchercore.install.plan.ExecutionPlan;
import net.technicpack.launchercore.install.plan.PlanNode;
import net.technicpack.rest.RestfulAPIException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class UpdatePlannerTest {
  @TempDir Path tempDir;

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(
      strings = {
        " ",
        ".",
        "..",
        "../outside",
        "..\\outside",
        "nested/font.ttf",
        "nested\\font.ttf",
        "/absolute",
        "C:\\absolute",
        "C:relative",
        "\\\\server\\share\\font.ttf",
        "font.ttf:stream",
        "font.ttf.",
        "font.ttf ",
        "NUL",
        "con.ttf",
        "COM1.ttf",
        "font\0.ttf"
      })
  void rejectsUnsafeResourceNamesBeforePlanningDownloads(String filename) {
    LauncherFileSystem fileSystem = new LauncherFileSystem(tempDir);
    assertThrows(DownloadException.class, () -> planResource(fileSystem, filename));
  }

  @Test
  void rejectsResourceSymlinksBeforeVerifyingOrReplacingFiles() throws Exception {
    LauncherFileSystem fileSystem = new LauncherFileSystem(tempDir);
    Path outside = Files.createFile(tempDir.resolve("outside"));
    try {
      Files.createSymbolicLink(
          fileSystem.getLauncherAssetsDirectory().resolve("font.ttf"), outside);
    } catch (UnsupportedOperationException | FileSystemException unavailable) {
      assumeTrue(false, "Symbolic links unavailable: " + unavailable);
    }

    assertThrows(DownloadException.class, () -> planResource(fileSystem, "font.ttf"));
  }

  @Test
  void rejectsResourceTempSymlinksForCompressedResources() throws Exception {
    LauncherFileSystem fileSystem = new LauncherFileSystem(tempDir);
    Path outside = Files.createFile(tempDir.resolve("outside-temp"));
    try {
      Files.createSymbolicLink(
          fileSystem.getLauncherAssetsDirectory().resolve("font.ttf.temp"), outside);
    } catch (UnsupportedOperationException | FileSystemException unavailable) {
      assumeTrue(false, "Symbolic links unavailable: " + unavailable);
    }

    assertThrows(
        DownloadException.class,
        () -> planResource(fileSystem, "font.ttf", "https://example.invalid/font.ttf.zst"));
  }

  @Test
  void allowsUncompressedResourceWhenTempSymlinkExists() throws Exception {
    LauncherFileSystem fileSystem = new LauncherFileSystem(tempDir);
    Path outside = Files.createFile(tempDir.resolve("outside-temp"));
    try {
      Files.createSymbolicLink(
          fileSystem.getLauncherAssetsDirectory().resolve("font.ttf.temp"), outside);
    } catch (UnsupportedOperationException | FileSystemException unavailable) {
      assumeTrue(false, "Symbolic links unavailable: " + unavailable);
    }

    ExecutionPlan<UpdatePlanner.UpdateContext> plan = planResource(fileSystem, "font.ttf");
    assertEquals("download-resource-font.ttf", plan.getNodes().iterator().next().getId());
  }

  @Test
  void rejectsLinkedLauncherAssetsDirectoryBeforePlanningDownloads() throws Exception {
    Path root = tempDir.resolve("launcher-linked-assets");
    Path outsideAssets = Files.createDirectories(tempDir.resolve("outside-assets"));
    Files.createDirectories(root.resolve("assets"));
    try {
      Files.createSymbolicLink(root.resolve("assets").resolve("launcher"), outsideAssets);
    } catch (UnsupportedOperationException | FileSystemException unavailable) {
      assumeTrue(false, "Symbolic links unavailable: " + unavailable);
    }
    LauncherFileSystem fileSystem = new LauncherFileSystem(root);

    assertThrows(DownloadException.class, () -> planResource(fileSystem, "font.ttf"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"OpenSans+Cyberbit.ttf", "Raleway+FireflySung.ttf"})
  void preservesPublishedFontNames(String filename) throws Exception {
    ExecutionPlan<UpdatePlanner.UpdateContext> plan =
        planResource(new LauncherFileSystem(tempDir), filename);
    assertEquals("download-resource-" + filename, plan.getNodes().iterator().next().getId());
  }

  private ExecutionPlan<UpdatePlanner.UpdateContext> planResource(
      LauncherFileSystem fileSystem, String filename) throws Exception {
    return planResource(fileSystem, filename, null);
  }

  private ExecutionPlan<UpdatePlanner.UpdateContext> planResource(
      LauncherFileSystem fileSystem, String filename, String zstdUrl) throws Exception {
    String zstdField = zstdUrl == null ? "" : ",\"zstdUrl\":" + new Gson().toJson(zstdUrl);
    StreamVersion version =
        parseVersion(
            "{\"build\":5,\"resources\":[{\"filename\":"
                + new Gson().toJson(filename)
                + ",\"url\":\"https://example.invalid/font.ttf\""
                + zstdField
                + "}]}");
    UpdatePlanner.UpdatePlanRequest request =
        new UpdatePlanner.UpdatePlanRequest(
            "stable4",
            5,
            false,
            false,
            "/tmp/launcher.jar",
            tempDir.resolve("temp.jar"),
            "Launcher Update",
            "Launching mover...",
            "Downloading: %s",
            "Launcher Update");
    return new UpdatePlanner(fileSystem).planUpdater(new FixedUpdateStream(version), request);
  }

  @Test
  void plannerIncludesResourceDownloadsAndMoverLaunchBeforeExecutionStarts() throws Exception {
    LauncherFileSystem fileSystem = new LauncherFileSystem(tempDir.resolve("launcher-root"));
    UpdatePlanner planner = new UpdatePlanner(fileSystem);

    StreamVersion version =
        parseVersion(
            "{\n"
                + "  \"build\": 5,\n"
                + "  \"url\": {\n"
                + "    \"jar\": \"https://example.invalid/launcher.jar\",\n"
                + "    \"exe\": \"https://example.invalid/launcher.exe\"\n"
                + "  },\n"
                + "  \"resources\": [\n"
                + "    {\n"
                + "      \"filename\": \"discover.json\",\n"
                + "      \"url\": \"https://example.invalid/discover.json\"\n"
                + "    }\n"
                + "  ]\n"
                + "}");

    UpdatePlanner.UpdatePlanRequest request =
        new UpdatePlanner.UpdatePlanRequest(
            "stable",
            4,
            false,
            false,
            "/tmp/current-launcher.jar",
            tempDir.resolve("temp-launcher.jar"),
            "Launcher Update",
            "Launching mover...",
            "Downloading Launcher Asset: %s",
            "Launcher Update");

    ExecutionPlan<UpdatePlanner.UpdateContext> plan =
        planner.planUpdater(new FixedUpdateStream(version), request);

    List<String> nodeIds =
        plan.getNodes().stream().map(PlanNode::getId).collect(Collectors.toList());

    assertEquals(
        Arrays.asList(
            "download-resource-discover.json", "download-launcher-update", "launch-mover"),
        nodeIds);
    assertEquals(
        "Downloading Launcher Asset: discover.json",
        plan.getNodes().stream()
            .filter(node -> node.getId().equals("download-resource-discover.json"))
            .findFirst()
            .orElseThrow(AssertionError::new)
            .getDescription());
    assertEquals(
        Arrays.asList("download-launcher-update"),
        plan.getNodes().stream()
            .filter(node -> node.getId().equals("launch-mover"))
            .findFirst()
            .orElseThrow(AssertionError::new)
            .getDependencies());
  }

  @Test
  void plannerOmitsLauncherUpdateNodesWhenBuildIsCurrent() throws Exception {
    LauncherFileSystem fileSystem = new LauncherFileSystem(tempDir.resolve("launcher-root"));
    UpdatePlanner planner = new UpdatePlanner(fileSystem);

    StreamVersion version =
        parseVersion(
            "{\n"
                + "  \"build\": 5,\n"
                + "  \"url\": {\n"
                + "    \"jar\": \"https://example.invalid/launcher.jar\",\n"
                + "    \"exe\": \"https://example.invalid/launcher.exe\"\n"
                + "  },\n"
                + "  \"resources\": [\n"
                + "    {\n"
                + "      \"filename\": \"discover.json\",\n"
                + "      \"url\": \"https://example.invalid/discover.json\"\n"
                + "    }\n"
                + "  ]\n"
                + "}");

    UpdatePlanner.UpdatePlanRequest request =
        new UpdatePlanner.UpdatePlanRequest(
            "stable",
            5,
            false,
            false,
            "/tmp/current-launcher.jar",
            tempDir.resolve("temp-launcher.jar"),
            "Launcher Update",
            "Launching mover...",
            "Downloading Launcher Asset: %s",
            "Launcher Update");

    ExecutionPlan<UpdatePlanner.UpdateContext> plan =
        planner.planUpdater(new FixedUpdateStream(version), request);

    List<String> nodeIds =
        plan.getNodes().stream().map(PlanNode::getId).collect(Collectors.toList());

    assertEquals(Arrays.asList("download-resource-discover.json"), nodeIds);
    assertTrue(plan.getNodes().stream().noneMatch(node -> node.getId().equals("launch-mover")));
  }

  @Test
  void plannerUsesGenericPhaseLabelAndZeroWeightForLauncherHandoff() throws Exception {
    LauncherFileSystem fileSystem = new LauncherFileSystem(tempDir.resolve("launcher-root"));
    UpdatePlanner planner = new UpdatePlanner(fileSystem);

    StreamVersion version =
        parseVersion(
            "{\n"
                + "  \"build\": 5,\n"
                + "  \"url\": {\n"
                + "    \"jar\": \"https://example.invalid/launcher.jar\",\n"
                + "    \"exe\": \"https://example.invalid/launcher.exe\"\n"
                + "  },\n"
                + "  \"resources\": []\n"
                + "}");

    UpdatePlanner.UpdatePlanRequest request =
        new UpdatePlanner.UpdatePlanRequest(
            "stable",
            4,
            false,
            false,
            "/tmp/current-launcher.jar",
            tempDir.resolve("temp.jar"),
            "Launcher Update",
            "Launching mover...",
            "Downloading Launcher Asset: %s",
            "Launcher Update");

    ExecutionPlan<UpdatePlanner.UpdateContext> plan =
        planner.planUpdater(new FixedUpdateStream(version), request);

    assertEquals("Launcher Update", plan.getPhases().iterator().next().getLabel());
    assertEquals(
        "Launcher Update",
        plan.getNodes().stream()
            .filter(node -> node.getId().equals("download-launcher-update"))
            .findFirst()
            .orElseThrow(AssertionError::new)
            .getDescription());
    assertEquals(
        0.0f,
        plan.getNodes().stream()
            .filter(node -> node.getId().equals("launch-mover"))
            .findFirst()
            .orElseThrow(AssertionError::new)
            .getWeight(),
        0.0001f);
  }

  @Test
  void moverPlanDoesNotReserveProgressForFinalLaunchHandoff() {
    UpdatePlanner planner = new UpdatePlanner(null);

    ExecutionPlan<UpdatePlanner.UpdateContext> plan =
        planner.planMover(
            new UpdatePlanner.MoverPlanRequest(
                tempDir.resolve("launcher.jar"),
                false,
                "Copying update...",
                "Launching Technic..."));

    assertEquals(
        0.0f,
        plan.getNodes().stream()
            .filter(node -> node.getId().equals("launch-launcher-mode"))
            .findFirst()
            .orElseThrow(AssertionError::new)
            .getWeight(),
        0.0001f);
  }

  private static StreamVersion parseVersion(String json) {
    return new Gson().fromJson(json, StreamVersion.class);
  }

  private static class FixedUpdateStream implements IUpdateStream {
    private final StreamVersion version;

    private FixedUpdateStream(StreamVersion version) {
      this.version = version;
    }

    @Override
    public StreamVersion getStreamVersion(String stream) throws RestfulAPIException {
      return version;
    }
  }
}
