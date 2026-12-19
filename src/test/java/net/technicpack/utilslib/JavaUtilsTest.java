package net.technicpack.utilslib;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class JavaUtilsTest {
  @ParameterizedTest
  @CsvSource({
    "amd64, x64",
    "x86_64, x64",
    "X64, x64",
    "x86, x86",
    "i386, x86",
    "i486, x86",
    "i586, x86",
    "i686, x86",
    "aarch64, arm64",
    "arm64, arm64",
    "arm, arm32",
    "arm32, arm32",
    "armv6l, arm32",
    "armv7l, arm32",
    "armv8l, arm32"
  })
  void normalizesArchitectureAliases(String osArch, String expected) {
    assertEquals(expected, JavaUtils.normalizeNativeArchitecture(osArch));
  }

  @Test
  void leavesUnknownArchitecturesUnnormalized() {
    assertNull(JavaUtils.normalizeNativeArchitecture("ppc64le"));
    assertNull(JavaUtils.normalizeNativeArchitecture(""));
    assertNull(JavaUtils.normalizeNativeArchitecture(null));
  }
}
