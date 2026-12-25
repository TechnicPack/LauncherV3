package net.technicpack.utilslib;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;

public final class PathUtils {
  private PathUtils() {}

  /**
   * Resolves a target strictly below an existing root, allowing the root itself to be a symlink.
   * Relative targets are relative to the root. Every existing child symlink must resolve within the
   * real root, including the final target; dangling links fail closed. This is a filesystem
   * preflight, not protection against an external process replacing path components after the
   * check.
   */
  public static Path checkedPath(Path root, Path target) throws IOException {
    Path normalizedRoot = root.toAbsolutePath().normalize();
    Path normalizedTarget =
        (target.isAbsolute() ? target : normalizedRoot.resolve(target))
            .toAbsolutePath()
            .normalize();
    if (normalizedTarget.equals(normalizedRoot) || !normalizedTarget.startsWith(normalizedRoot)) {
      throw new IOException(
          "Installer path must be strictly below " + normalizedRoot + ": " + target);
    }

    Path realRoot = normalizedRoot.toRealPath();
    Path child = normalizedRoot;
    for (Path component : normalizedRoot.relativize(normalizedTarget)) {
      child = child.resolve(component);
      BasicFileAttributes attributes;
      try {
        attributes =
            Files.readAttributes(child, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
      } catch (NoSuchFileException missing) {
        // No deeper component can exist once an ordinary path component is absent.
        break;
      }
      if (attributes.isSymbolicLink() && !child.toRealPath().startsWith(realRoot)) {
        throw new IOException("Installer path escapes through a symlink: " + child);
      }
    }
    return normalizedTarget;
  }
}
