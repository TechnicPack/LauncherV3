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

package net.technicpack.minecraftcore.mojang.version.builder.retrievers;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.logging.Level;
import net.technicpack.launchercore.util.AtomicJsonWriter;
import net.technicpack.launchercore.util.DownloadListener;
import net.technicpack.minecraftcore.MojangUtils;
import net.technicpack.minecraftcore.mojang.version.builder.MinecraftVersionInfoRetriever;
import net.technicpack.minecraftcore.mojang.version.io.MinecraftVersionInfo;
import net.technicpack.utilslib.CryptoUtils;
import net.technicpack.utilslib.Urls;
import net.technicpack.utilslib.Utils;

public class HttpMinecraftVersionInfoRetriever implements MinecraftVersionInfoRetriever {

  private final String baseUrl;
  private final DownloadListener listener;
  private final int connectTimeoutMillis;
  private final int readTimeoutMillis;

  public HttpMinecraftVersionInfoRetriever(String baseUrl, DownloadListener listener) {
    this(baseUrl, listener, 5000, 5000);
  }

  HttpMinecraftVersionInfoRetriever(
      String baseUrl, DownloadListener listener, int connectTimeoutMillis, int readTimeoutMillis) {
    this.baseUrl = baseUrl;
    this.listener = listener;
    this.connectTimeoutMillis = connectTimeoutMillis;
    this.readTimeoutMillis = readTimeoutMillis;
  }

  public boolean isManagedVersion(File target, String key) {
    if (!target.exists()) {
      return true;
    }
    try {
      JsonElement tree = readTree(target.toPath());
      if (tree != null && tree.isJsonObject()) {
        JsonObject object = tree.getAsJsonObject();
        if ((object.has("id")
                && object.get("id").isJsonPrimitive()
                && object.get("id").getAsJsonPrimitive().isString()
                && !hasMatchingId(object, key))
            || hasParent(object)) {
          return false;
        }
        if (isStandalone(object, key)) {
          return true;
        }
      }
    } catch (IOException | RuntimeException ignored) {
      // Only recorded HTTP provenance permits repairing ambiguous or damaged files.
    }
    CacheState state = readState(target.toPath());
    return state != null && versionUrl(key).equals(state.url);
  }

  @Override
  public void retrieveVersion(File target, String key) throws InterruptedException, IOException {
    checkInterrupted();
    reportProgress(target, 0F);
    Path path = target.toPath();
    String url = versionUrl(key);
    HttpURLConnection connection = null;
    try {
      CacheState state = readState(path);
      boolean matchingCache =
          state != null
              && url.equals(state.url)
              && isUsable(path, key)
              && matchesDigest(path, state);
      checkInterrupted();
      connection = Utils.openHttpConnection(new URL(url));
      connection.setConnectTimeout(connectTimeoutMillis);
      connection.setReadTimeout(readTimeoutMillis);
      connection.setRequestMethod("GET");
      connection.setInstanceFollowRedirects(false);
      if (matchingCache) {
        if (state.etag != null) {
          connection.setRequestProperty("If-None-Match", state.etag);
        } else if (state.lastModified != null) {
          connection.setRequestProperty("If-Modified-Since", state.lastModified);
        }
      }
      int status = connection.getResponseCode();
      checkInterrupted();
      if (status == HttpURLConnection.HTTP_NOT_MODIFIED) {
        if (!matchingCache || !matchesDigest(path, state) || !isUsable(path, key)) {
          throw new IOException("Received 304 without matching usable Minecraft metadata");
        }
      } else if (status == HttpURLConnection.HTTP_OK) {
        JsonElement tree;
        try (Reader reader =
            new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8)) {
          tree = MojangUtils.getGson().fromJson(reader, JsonElement.class);
        }
        checkInterrupted();
        validate(tree, key);
        Files.createDirectories(path.toAbsolutePath().getParent());
        checkInterrupted();
        AtomicJsonWriter.write(path, tree, MojangUtils.getGson());
        try {
          CacheState updated = new CacheState();
          updated.url = url;
          updated.etag = connection.getHeaderField("ETag");
          updated.lastModified = connection.getHeaderField("Last-Modified");
          updated.sha256 = CryptoUtils.getSHA256(path);
          if (updated.sha256 == null) {
            throw new IOException("Unable to hash published Minecraft metadata");
          }
          AtomicJsonWriter.write(statePath(path), updated, MojangUtils.getGson());
        } catch (IOException | RuntimeException e) {
          checkInterrupted();
          Utils.getLogger()
              .log(Level.WARNING, "Unable to save Minecraft metadata cache state for " + key, e);
        }
      } else {
        throw new IOException("Minecraft metadata request returned HTTP " + status);
      }
    } catch (IOException | RuntimeException e) {
      checkInterrupted();
      boolean usableCache = isUsable(path, key);
      checkInterrupted();
      if (!usableCache) {
        throw new IOException("Unable to refresh Minecraft metadata for " + key, e);
      }
      Utils.getLogger()
          .log(
              Level.WARNING,
              "Unable to refresh Minecraft metadata for " + key + "; using cached metadata",
              e);
    } finally {
      if (connection != null) {
        connection.disconnect();
      }
    }
    checkInterrupted();
    reportProgress(target, 100F);
  }

  private String versionUrl(String key) {
    String encodedKey = Urls.pathSegment(key);
    return baseUrl + encodedKey + "/" + encodedKey + ".json";
  }

  private static Path statePath(Path target) {
    return target.resolveSibling(target.getFileName() + ".http-cache.json");
  }

  private static CacheState readState(Path target) {
    try (Reader reader = Files.newBufferedReader(statePath(target), StandardCharsets.UTF_8)) {
      return MojangUtils.getGson().fromJson(reader, CacheState.class);
    } catch (IOException | RuntimeException ignored) {
      return null;
    }
  }

  private static JsonElement readTree(Path path) throws IOException {
    try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
      return MojangUtils.getGson().fromJson(reader, JsonElement.class);
    }
  }

  private static boolean hasMatchingId(JsonObject object, String key) {
    JsonElement id = object.get("id");
    return id != null
        && id.isJsonPrimitive()
        && id.getAsJsonPrimitive().isString()
        && key.equals(id.getAsString());
  }

  private static boolean hasParent(JsonObject object) {
    return object.has("inheritsFrom") && !object.get("inheritsFrom").isJsonNull();
  }

  private static boolean isStandalone(JsonObject object, String key) {
    return hasMatchingId(object, key)
        && !hasParent(object)
        && object.has("libraries")
        && object.get("libraries").isJsonArray()
        && object.has("downloads")
        && object.get("downloads").isJsonObject();
  }

  private static void validate(JsonElement tree, String key) throws IOException {
    if (tree == null || !tree.isJsonObject() || !isStandalone(tree.getAsJsonObject(), key)) {
      throw new IOException("Invalid standalone Minecraft metadata for " + key);
    }
    MinecraftVersionInfo version = MojangUtils.getGson().fromJson(tree, MinecraftVersionInfo.class);
    if (version == null
        || version.getMainClass() == null
        || version.getMainClass().isEmpty()
        || version.getLibraries() == null) {
      throw new IOException("Unusable Minecraft metadata for " + key);
    }
  }

  private static boolean isUsable(Path path, String key) {
    try {
      validate(readTree(path), key);
      return true;
    } catch (IOException | RuntimeException ignored) {
      return false;
    }
  }

  private static boolean matchesDigest(Path path, CacheState state) {
    return state.sha256 != null && state.sha256.equals(CryptoUtils.getSHA256(path));
  }

  private static void checkInterrupted() throws InterruptedException {
    if (Thread.currentThread().isInterrupted()) {
      throw new InterruptedException("Minecraft metadata retrieval interrupted");
    }
  }

  private void reportProgress(File target, float progress) {
    if (listener != null) {
      listener.stateChanged(target.getName(), progress);
    }
  }

  private static class CacheState {
    private String url;
    private String etag;
    private String lastModified;
    private String sha256;
  }
}
