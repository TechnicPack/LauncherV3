/*
 * This file is part of Technic Minecraft Core.
 * Copyright ©2015 Syndicate, LLC
 *
 * Technic Minecraft Core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Technic Minecraft Core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License,
 * as well as a copy of the GNU Lesser General Public License,
 * along with Technic Minecraft Core.  If not, see <http://www.gnu.org/licenses/>.
 */

package net.technicpack.minecraftcore;

import com.google.api.client.http.*;
import com.google.api.client.json.JsonFactory;
import com.google.api.client.json.JsonObjectParser;
import com.google.api.client.json.gson.GsonFactory;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Date;
import java.util.logging.Level;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.technicpack.launcher.io.IUserTypeInstanceCreator;
import net.technicpack.launchercore.auth.IUserType;
import net.technicpack.minecraftcore.mojang.java.JavaRuntimesIndex;
import net.technicpack.minecraftcore.mojang.version.IMinecraftVersionInfo;
import net.technicpack.minecraftcore.mojang.version.io.MinecraftVersionInfo;
import net.technicpack.minecraftcore.mojang.version.io.MinecraftVersionInfoDeserializer;
import net.technicpack.minecraftcore.mojang.version.io.Rule;
import net.technicpack.minecraftcore.mojang.version.io.RuleAdapter;
import net.technicpack.minecraftcore.mojang.version.io.argument.ArgumentList;
import net.technicpack.minecraftcore.mojang.version.io.argument.ArgumentListAdapter;
import net.technicpack.utilslib.DateTypeAdapter;
import net.technicpack.utilslib.LauncherTls;
import net.technicpack.utilslib.LowerCaseEnumTypeAdapterFactory;
import net.technicpack.utilslib.Utils;
import org.apache.maven.artifact.versioning.ComparableVersion;

public class MojangUtils {
  private static final HttpTransport HTTP_TRANSPORT = LauncherTls.createHttpTransport();
  private static final JsonFactory JSON_FACTORY = new GsonFactory();
  private static final HttpRequestFactory REQUEST_FACTORY;
  private static final Pattern CLEANROOM_VERSION_ID = Pattern.compile("^Cleanroom-[0-9]");
  private static final Pattern WINDOWS_DEVICE_NAME =
      Pattern.compile("(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(\\..*)?", Pattern.CASE_INSENSITIVE);

  public static final String assets = "https://resources.download.minecraft.net/";

  public static final String RUNTIMES_URL =
      "https://launchermeta.mojang.com/v1/products/java-runtime/2ec0cc96c44e5a76b9c8b7c39df7210883d12871/all.json";
  private static JavaRuntimesIndex javaRuntimesIndex;

  public static String getResourceUrl(String hash) {
    return assets + hash.substring(0, 2) + "/" + hash;
  }

  private static final Gson gson;

  static {
    GsonBuilder builder = new GsonBuilder();
    builder.registerTypeAdapterFactory(new LowerCaseEnumTypeAdapterFactory());
    builder.registerTypeAdapter(Date.class, new DateTypeAdapter());
    builder.registerTypeAdapter(ArgumentList.class, new ArgumentListAdapter());
    builder.registerTypeAdapter(Rule.class, new RuleAdapter());
    builder.registerTypeAdapter(IUserType.class, new IUserTypeInstanceCreator());
    builder.registerTypeAdapter(MinecraftVersionInfo.class, new MinecraftVersionInfoDeserializer());
    builder.enableComplexMapKeySerialization();
    builder.setPrettyPrinting();
    gson = builder.create();

    REQUEST_FACTORY =
        HTTP_TRANSPORT.createRequestFactory(
            request -> request.setParser(new JsonObjectParser(JSON_FACTORY)));
  }

  public static Gson getGson() {
    return gson;
  }

  public static boolean isLegacyVersion(String version) {
    try {
      final String[] versionParts = version.split("[.-]", 3);
      if (versionParts.length < 2) return false;

      return Integer.parseInt(versionParts[0]) == 1 && Integer.parseInt(versionParts[1]) < 6;
    } catch (NumberFormatException e) {
      return false;
    }
  }

  public static boolean hasModernMinecraftForge(IMinecraftVersionInfo version) {
    Pattern p = Pattern.compile("^(?<mc>[0-9.]+)-forge-(?<forge>[0-9.]+)$");
    Matcher m = p.matcher(version.getId());

    if (!m.matches()) {
      return false;
    }

    final String mcVersionString = m.group("mc");

    final ComparableVersion mcVersion = new ComparableVersion(mcVersionString);
    final ComparableVersion forgeVersion = new ComparableVersion(m.group("forge"));

    // The new Forge installer exists in:
    // Forge for MC 1.13+
    // Forge for MC 1.12.2, after the version 14.23.5.2847

    if (mcVersion.compareTo(new ComparableVersion("1.13")) >= 0) return true;

    if (mcVersionString.equals("1.12.2")
        && forgeVersion.compareTo(new ComparableVersion("14.23.5.2847")) > 0) return true;

    return false;
  }

  public static boolean hasNeoForge(IMinecraftVersionInfo version) {
    Pattern p = Pattern.compile("^neoforge-(?<forge>[0-9.]+)");
    Matcher m = p.matcher(version.getId());

    return m.lookingAt();
  }

  /**
   * Cleanroom (the 1.12.2 Forge replacement) ships a Forge-style installer whose version ID is
   * {@code Cleanroom-<version>}, with its own Foundation bootstrap as the main class.
   */
  public static boolean hasCleanroom(IMinecraftVersionInfo version) {
    return isCleanroomVersionId(version.getId());
  }

  /** Whether a version ID names a Cleanroom release: {@code Cleanroom-} followed by a digit. */
  public static boolean isCleanroomVersionId(String id) {
    return id != null && CLEANROOM_VERSION_ID.matcher(id).lookingAt();
  }

  /**
   * Whether the version comes from a modern installer (Forge 1.12.2 after 14.23.5.2847, Forge
   * 1.13+, NeoForge or Cleanroom): it is launched from a canonical vanilla jar copy and its
   * modpack.jar is an installer, not a classpath payload.
   */
  public static boolean hasModernModLoader(IMinecraftVersionInfo version) {
    return hasModernMinecraftForge(version) || hasNeoForge(version) || hasCleanroom(version);
  }

  /** Returns the prepared vanilla client copy whose filename matches native loader metadata. */
  public static Path getModernLaunchJar(Path binDirectory, String versionId) {
    if (binDirectory == null
        || versionId == null
        || versionId.isEmpty()
        || versionId.equals(".")
        || versionId.equals("..")
        || versionId.endsWith(".")
        || versionId.endsWith(" ")) {
      throw new IllegalArgumentException("Invalid native launch version ID: " + versionId);
    }
    for (int i = 0; i < versionId.length(); i++) {
      char character = versionId.charAt(i);
      if (Character.isISOControl(character) || "/\\:;<>\"|?*".indexOf(character) >= 0) {
        throw new IllegalArgumentException("Invalid native launch version ID: " + versionId);
      }
    }
    if (WINDOWS_DEVICE_NAME.matcher(versionId).matches()) {
      throw new IllegalArgumentException("Invalid native launch version ID: " + versionId);
    }
    return binDirectory
        .toAbsolutePath()
        .normalize()
        .resolve("native-launch")
        .resolve(versionId + ".jar");
  }

  public static JavaRuntimesIndex getJavaRuntimesIndex(Path cachedIndexPath) {
    if (javaRuntimesIndex != null) return javaRuntimesIndex;

    // First, try to get a fresh version of the index
    try {
      HttpRequest request = REQUEST_FACTORY.buildGetRequest(new GenericUrl(RUNTIMES_URL));
      HttpResponse httpResponse = request.execute();
      try (Reader reader =
          new BufferedReader(
              new InputStreamReader(httpResponse.getContent(), StandardCharsets.UTF_8))) {
        javaRuntimesIndex = gson.fromJson(reader, JavaRuntimesIndex.class);
        // Save it to a cache file so we can use it if requests fail in the future
        try (Writer writer = Files.newBufferedWriter(cachedIndexPath, StandardCharsets.UTF_8)) {
          gson.toJson(javaRuntimesIndex, writer);
        } catch (IOException ex) {
          Utils.getLogger().log(Level.WARNING, "Failed to save Java runtimes index to cache", ex);
        }
        return javaRuntimesIndex;
      }
    } catch (JsonParseException | IOException e) {
      Utils.getLogger().log(Level.SEVERE, "Failed to get Java runtimes index", e);

      if (Files.exists(cachedIndexPath)) {
        // If we failed to get a fresh version, try to use the cached version
        Utils.getLogger().log(Level.WARNING, "Using cached Java runtimes index");
        try (Reader reader = Files.newBufferedReader(cachedIndexPath, StandardCharsets.UTF_8)) {
          return gson.fromJson(reader, JavaRuntimesIndex.class);
        } catch (IOException ex) {
          Utils.getLogger().log(Level.SEVERE, "Failed to load Java runtimes index from cache", ex);
        }
      } else {
        Utils.getLogger().log(Level.SEVERE, "No cached Java runtimes index found");
      }

      // When everything else fails, return null
      return null;
    }
  }
}
