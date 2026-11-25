/*
 * This file is part of Technic Launcher Core.
 * Copyright ©2015 Syndicate, LLC
 *
 * Technic Launcher Core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Technic Launcher Core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License,
 * as well as a copy of the GNU Lesser General Public License,
 * along with Technic Launcher Core.  If not, see <http://www.gnu.org/licenses/>.
 */

package net.technicpack.launchercore.modpacks;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import javax.swing.SwingUtilities;
import net.technicpack.launcher.io.InstalledPackStore;
import net.technicpack.launcher.io.LauncherFileSystem;
import net.technicpack.launchercore.modpacks.sources.IAuthoritativePackSource;
import net.technicpack.launchercore.modpacks.sources.IModpackTagBuilder;
import net.technicpack.launchercore.modpacks.sources.IPackSource;
import net.technicpack.rest.io.PackInfo;
import net.technicpack.utilslib.Utils;

public class PackLoadJob implements Runnable {
  private LauncherFileSystem fileSystem;
  private IModpackTagBuilder tagBuilder;
  private IAuthoritativePackSource authoritativeSource;
  private InstalledPackStore packStore;
  private Collection<IPackSource> packSources;
  private IModpackContainer container;
  private boolean doLoadRepository;
  private Map<String, ModpackModel> processedModpacks = new HashMap<>();
  // EDT-confined, including the interval between worker completion and result application.
  private final Set<String> pendingMetadata = new HashSet<>();

  private boolean isCancelled = false;

  public PackLoadJob(
      LauncherFileSystem fileSystem,
      InstalledPackStore packStore,
      IAuthoritativePackSource authoritativeSource,
      Collection<IPackSource> packSources,
      IModpackContainer container,
      IModpackTagBuilder tagBuilder,
      boolean doLoadRepository) {
    this.packStore = packStore;
    this.authoritativeSource = authoritativeSource;
    this.packSources = packSources;
    this.container = container;
    this.tagBuilder = tagBuilder;
    this.fileSystem = fileSystem;
    this.doLoadRepository = doLoadRepository;
    container.clear();
  }

  // Stop adding & updating packs from this job.  Used for instance in the search bar: if the user
  // types out 3 letters
  // we want to search for what they typed, but if they keep typing we want to cancel the created
  // job and make a new one

  // This method forces the cancel to occur on the dispatch thread, since addPack always takes place
  // on the dispatch thread,
  // so we don't have to worry about an addPack being halfway through completion if this object is
  // saying it's cancelled
  public void cancel() {
    if (SwingUtilities.isEventDispatchThread()) {
      isCancelled = true;
    } else {
      SwingUtilities.invokeLater(this::cancel);
    }
  }

  public boolean isCancelled() {
    return isCancelled;
  }

  @Override
  public void run() {

    int threadCount = 0;
    if (doLoadRepository) threadCount++;
    if (packSources != null) threadCount += packSources.size();
    Collection<Thread> threads = new ArrayList<>(threadCount);

    if (doLoadRepository) {
      for (final String packName : packStore.getPackNames()) {
        InstalledPack pack = packStore.getInstalledPacks().get(packName);
        addPackThreadSafe(pack, null, -1);
      }
    }

    if (packSources != null) {
      for (final IPackSource packSource : packSources) {
        Thread packSourceThread =
            new Thread(packSource.getSourceName() + " Loading Thread") {
              @Override
              public void run() {
                for (PackInfo info : packSource.getPublicPacks()) {
                  addPackThreadSafe(null, info, packSource.getPriority(info));
                }
              }
            };

        threads.add(packSourceThread);
        packSourceThread.start();
      }
    }

    for (Thread thread : threads) {
      try {
        thread.join();
      } catch (InterruptedException e) {
      }
    }

    refreshCompleteThreadSafe();
  }

  protected void refreshCompleteThreadSafe() {
    SwingUtilities.invokeLater(() -> container.refreshComplete());
  }

  protected void addPackThreadSafe(
      final InstalledPack pack, final PackInfo packInfo, final int priority) {
    SwingUtilities.invokeLater(() -> addPack(pack, packInfo, priority));
  }

  protected void addPack(final InstalledPack pack, final PackInfo packInfo, final int priority) {
    if (pack == null && packInfo == null || isCancelled) return;

    String name = ModpackModel.resolveName(pack, packInfo);
    if (name == null) return;

    ModpackModel modpack;
    boolean newModpackModel = true;
    if (processedModpacks.containsKey(name)) {
      modpack = processedModpacks.get(name);
      newModpackModel = false;
      if (modpack.getInstalledPack() == null && pack != null) {
        modpack.setInstalledPack(pack, packStore);
      }

      if (packInfo != null) {
        modpack.setPackInfo(packInfo);
        modpack.updatePriority(priority);
      }
    } else {
      modpack = new ModpackModel(pack, packInfo, packStore, fileSystem);
      modpack.updatePriority(priority);

      if (packInfo == null) modpack.setIsPlatform(false);

      processedModpacks.put(name, modpack);
    }

    if (modpack.getInstalledPack() == null
        && !doLoadRepository
        && packStore.getInstalledPacks().containsKey(modpack.getName())) {
      modpack.setInstalledPack(packStore.getInstalledPacks().get(modpack.getName()), packStore);
    }

    PackInfo existingInfo = modpack.getPackInfo();
    if (existingInfo == null || !existingInfo.isComplete()) {
      if (pendingMetadata.add(name)) {
        try {
          new Thread(() -> resolvePackInfo(name, pack, existingInfo, priority)).start();
        } catch (RuntimeException | Error e) {
          pendingMetadata.remove(name);
          throw e;
        }
      } else {
        Utils.getLogger().fine(() -> "Modpack metadata already pending: pack=" + name);
      }
    }

    if (modpack != null && tagBuilder != null) modpack.updateTags(tagBuilder);

    if (newModpackModel) container.addModpackToContainer(modpack);
    else container.replaceModpackInContainer(modpack);
  }

  private void resolvePackInfo(
      String name, InstalledPack pack, PackInfo existingInfo, int priority) {
    PackInfo completeInfo = null;
    try {
      completeInfo =
          existingInfo == null
              ? authoritativeSource.getPackInfo(pack)
              : authoritativeSource.getCompletePackInfo(existingInfo);
    } finally {
      PackInfo result = completeInfo;
      SwingUtilities.invokeLater(() -> {
        try {
          if (result != null) addPack(null, result, priority);
        } finally {
          pendingMetadata.remove(name);
        }
      });
    }
  }
}
