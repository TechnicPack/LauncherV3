package net.technicpack.minecraftcore;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.technicpack.minecraftcore.mojang.version.IMinecraftVersionInfo;
import net.technicpack.minecraftcore.mojang.version.io.MinecraftVersionInfo;
import org.junit.jupiter.api.Test;

class MojangUtilsModLoaderTest {
  private static IMinecraftVersionInfo version(String id) {
    return MojangUtils.getGson()
        .fromJson(
            "{\"id\":\"" + id + "\",\"minecraftArguments\":\"x\",\"libraries\":[]}",
            MinecraftVersionInfo.class);
  }

  @Test
  void detectsCleanroomVersionIds() {
    assertTrue(MojangUtils.hasCleanroom(version("Cleanroom-0.7.21-alpha")));
    assertTrue(MojangUtils.hasModernModLoader(version("Cleanroom-0.7.21-alpha")));
    assertFalse(MojangUtils.hasCleanroom(version("1.12.2-forge-14.23.5.2864")));
    assertFalse(MojangUtils.hasCleanroom(version("1.12.2")));
  }

  @Test
  void cleanroomVersionIdRequiresADigitAfterThePrefix() {
    assertTrue(MojangUtils.isCleanroomVersionId("Cleanroom-0.7.21-alpha"));
    assertFalse(MojangUtils.isCleanroomVersionId("Cleanroom-evil"));
    assertFalse(MojangUtils.isCleanroomVersionId("Cleanroom-"));
    assertFalse(MojangUtils.isCleanroomVersionId("cleanroom-0.7.21"));
    assertFalse(MojangUtils.isCleanroomVersionId(null));
  }

  @Test
  void keepsExistingModernLoaderDetection() {
    assertTrue(MojangUtils.hasModernModLoader(version("1.12.2-forge-14.23.5.2864")));
    assertTrue(MojangUtils.hasModernModLoader(version("neoforge-21.1.1")));
    assertFalse(MojangUtils.hasModernModLoader(version("1.7.10-Forge10.13.4.1614-1.7.10")));
  }
}
