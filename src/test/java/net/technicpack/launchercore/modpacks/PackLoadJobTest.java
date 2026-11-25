package net.technicpack.launchercore.modpacks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.SwingUtilities;
import net.technicpack.launcher.io.InstalledPackStore;
import net.technicpack.launcher.io.LauncherFileSystem;
import net.technicpack.launchercore.modpacks.sources.IAuthoritativePackSource;
import net.technicpack.platform.io.PlatformPackInfo;
import net.technicpack.rest.io.PackInfo;
import net.technicpack.solder.io.SolderPackInfo;
import net.technicpack.utilslib.Utils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PackLoadJobTest {
  @TempDir Path tempDir;

  private MemoryModpackContainer container;
  private PackLoadJob job;
  private ControlledSource controlledSource;

  @BeforeEach
  void setUp() {
    container = new MemoryModpackContainer();
    job =
        new PackLoadJob(
            new LauncherFileSystem(tempDir.resolve("launcher-root")),
            new InstalledPackStore(tempDir.resolve("installedpacks.json")),
            new OfflinePackSource(),
            null,
            container,
            null,
            false);
  }

  @Test
  void unidentifiedEntriesDoNotReachContainer() {
    job.addPack(null, null, 1);
    job.addPack(null, new PlatformPackInfo(), 1);
    job.addPack(new InstalledPack(), new PlatformPackInfo(), 1);
    job.addPack(new InstalledPack("", InstalledPack.RECOMMENDED), new PlatformPackInfo(), 1);
    job.addPack(null, Utils.getGson().fromJson("{\"name\":\"   \"}", PlatformPackInfo.class), 1);

    assertTrue(container.getModpacks().isEmpty());
  }

  @Test
  void installedIdentityKeepsNamelessMetadataInTheSameContainerEntry() {
    InstalledPack installed = new InstalledPack("testpack", InstalledPack.RECOMMENDED);
    job.addPack(
        installed, Utils.getGson().fromJson("{\"name\":\"testpack\"}", PlatformPackInfo.class), 1);
    ModpackModel original = container.getModpacks().iterator().next();

    job.addPack(installed, new PlatformPackInfo(), 2);

    assertEquals(1, container.getModpacks().size());
    ModpackModel refreshed = container.getModpacks().iterator().next();
    assertSame(original, refreshed);
    assertEquals("testpack", refreshed.getName());
  }

  @Test
  void installedIdentityAdmitsNamelessMetadata() {
    job.addPack(
        new InstalledPack("testpack", InstalledPack.RECOMMENDED), new PlatformPackInfo(), 1);

    assertEquals(1, container.getModpacks().size());
    assertEquals("testpack", container.getModpacks().iterator().next().getName());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void installedAndDiscoveredEntriesSharePendingLookup(boolean discoveryFirst) throws Exception {
    useControlledSource();
    InstalledPack installed = new InstalledPack("testpack", InstalledPack.RECOMMENDED);
    SolderPackInfo discovered = discovery("testpack");
    PlatformPackInfo complete = complete("testpack");
    SwingUtilities.invokeAndWait(() -> {
      if (discoveryFirst) job.addPack(null, discovered, 6000);
      else job.addPack(installed, null, -1);
    });
    Lookup first = controlledSource.next();
    assertSame(discoveryFirst ? null : installed, first.installed);
    assertSame(discoveryFirst ? discovered : null, first.discovered);

    SwingUtilities.invokeAndWait(() -> {
      ModpackModel original = model("testpack");
      if (discoveryFirst) job.addPack(installed, null, -1);
      else job.addPack(null, discovered, 6000);
      assertSame(original, model("testpack"));
      assertSame(installed, original.getInstalledPack());
      assertEquals(6000, original.getPriority());
    });
    finish(first, complete);

    SwingUtilities.invokeAndWait(() -> {
      assertEquals(1, container.getModpacks().size());
      assertSame(complete, model("testpack").getPackInfo());
      assertSame(installed, model("testpack").getInstalledPack());
      assertEquals(6000, model("testpack").getPriority());
      job.addPack(null, discovery("testpack"), 7000);
      assertSame(complete, model("testpack").getPackInfo());
      assertEquals(7000, model("testpack").getPriority());
    });
    assertEquals(1, controlledSource.calls.get());
  }

  @Test
  void anotherPackResolvesWhileFirstLookupIsBlocked() throws Exception {
    useControlledSource();
    SwingUtilities.invokeAndWait(
        () -> job.addPack(new InstalledPack("slow", InstalledPack.RECOMMENDED), null, 1));
    Lookup slow = controlledSource.next();
    SwingUtilities.invokeAndWait(
        () -> job.addPack(new InstalledPack("healthy", InstalledPack.RECOMMENDED), null, 1));
    Lookup healthy = controlledSource.next();
    PlatformPackInfo healthyInfo = complete("healthy");
    finish(healthy, healthyInfo);

    SwingUtilities.invokeAndWait(() -> {
      assertSame(healthyInfo, model("healthy").getPackInfo());
      assertNull(model("slow").getPackInfo());
      assertEquals(1L, slow.release.getCount());
      assertTrue(slow.worker.isAlive());
    });
    finish(slow, complete("slow"));
    assertEquals(2, controlledSource.calls.get());
  }

  @Test
  void pendingLookupIncludesResultWaitingForEdtApplication() throws Exception {
    useControlledSource();
    SwingUtilities.invokeAndWait(
        () -> job.addPack(new InstalledPack("testpack", InstalledPack.RECOMMENDED), null, 1));
    Lookup first = controlledSource.next();
    PlatformPackInfo complete = complete("testpack");

    SwingUtilities.invokeAndWait(() -> {
      // The worker can finish, but its result cannot be applied while this EDT action runs.
      first.result = complete;
      first.release.countDown();
      first.awaitWorker();
      assertNull(model("testpack").getPackInfo());
      job.addPack(null, discovery("testpack"), 6000);
    });
    SwingUtilities.invokeAndWait(() -> {
      assertSame(complete, model("testpack").getPackInfo());
      assertEquals(6000, model("testpack").getPriority());
    });
    assertEquals(1, controlledSource.calls.get());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void installedEntryResolvesUsingExistingDiscoveryMetadata(boolean throwsFailure)
      throws Exception {
    useControlledSource();
    SolderPackInfo discovered = discovery("testpack");
    SwingUtilities.invokeAndWait(() -> job.addPack(null, discovered, 1));
    Lookup first = controlledSource.next();
    if (throwsFailure) first.failure = new IllegalStateException("Lookup failed");
    finish(first, null);
    assertSame(first.failure, first.uncaught);

    InstalledPack installed = new InstalledPack("testpack", InstalledPack.RECOMMENDED);
    SwingUtilities.invokeAndWait(() -> job.addPack(installed, null, 1));
    Lookup retry = controlledSource.next();
    assertNull(retry.installed);
    assertSame(discovered, retry.discovered);
    PlatformPackInfo complete = complete("testpack");
    finish(retry, complete);

    SwingUtilities.invokeAndWait(() -> {
      assertEquals(1, container.getModpacks().size());
      assertSame(complete, model("testpack").getPackInfo());
      assertSame(installed, model("testpack").getInstalledPack());
    });
    assertEquals(2, controlledSource.calls.get());
  }

  @Test
  void incompleteResultDoesNotStartAutomaticRetryButLaterArrivalCanRetry() throws Exception {
    useControlledSource();
    InstalledPack installed = new InstalledPack("testpack", InstalledPack.RECOMMENDED);
    SwingUtilities.invokeAndWait(() -> job.addPack(installed, null, 1));
    Lookup first = controlledSource.next();
    SolderPackInfo incomplete = discovery("testpack");
    finish(first, incomplete);
    assertEquals(1, controlledSource.calls.get());
    SwingUtilities.invokeAndWait(() -> {
      assertSame(incomplete, model("testpack").getPackInfo());
      job.addPack(installed, null, 1);
    });
    Lookup retry = controlledSource.next();
    assertSame(incomplete, retry.discovered);
    finish(retry, complete("testpack"));
    assertEquals(2, controlledSource.calls.get());
  }

  @Test
  void cancelledJobDoesNotPublishLateMetadata() throws Exception {
    useControlledSource();
    SwingUtilities.invokeAndWait(
        () -> job.addPack(new InstalledPack("testpack", InstalledPack.RECOMMENDED), null, 1));
    Lookup first = controlledSource.next();
    SwingUtilities.invokeAndWait(() -> {
      job.cancel();
      container.clear();
    });
    finish(first, complete("testpack"));
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(container.getModpacks().isEmpty());
      job.addPack(null, discovery("testpack"), 1);
      assertTrue(container.getModpacks().isEmpty());
    });
    assertEquals(1, controlledSource.calls.get());
  }

  @AfterEach
  void finishWorkers() throws Exception {
    if (controlledSource == null) return;
    SwingUtilities.invokeAndWait(job::cancel);
    controlledSource.closing = true;
    for (Lookup lookup : controlledSource.all) lookup.release.countDown();
    for (Lookup lookup : controlledSource.all) {
      lookup.awaitWorker();
      assertSame(lookup.failure, lookup.uncaught, "Unexpected metadata worker failure");
    }
    SwingUtilities.invokeAndWait(() -> {});
  }

  private void useControlledSource() {
    controlledSource = new ControlledSource();
    job =
        new PackLoadJob(
            new LauncherFileSystem(tempDir.resolve("launcher-root")),
            new InstalledPackStore(tempDir.resolve("installedpacks.json")),
            controlledSource,
            null,
            container,
            null,
            false);
  }

  private ModpackModel model(String name) {
    return container.getModpacks().stream()
        .filter(pack -> pack.getName().equals(name))
        .findFirst()
        .orElseThrow();
  }

  private static SolderPackInfo discovery(String name) {
    return Utils.getGson()
        .fromJson("{\"name\":\"" + name + "\",\"builds\":[\"1\"]}", SolderPackInfo.class);
  }

  private static PlatformPackInfo complete(String name) {
    return Utils.getGson()
        .fromJson(
            "{\"name\":\"" + name + "\",\"displayName\":\"Resolved title\",\"version\":\"1\"}",
            PlatformPackInfo.class);
  }

  private static void finish(Lookup lookup, PackInfo result) throws Exception {
    lookup.result = result;
    lookup.release.countDown();
    lookup.awaitWorker();
    // Worker completion guarantees result/cleanup was enqueued before this EDT barrier.
    SwingUtilities.invokeAndWait(() -> {});
  }

  private static final class Lookup {
    private final InstalledPack installed;
    private final PackInfo discovered;
    private final Thread worker = Thread.currentThread();
    private final CountDownLatch release = new CountDownLatch(1);
    private PackInfo result;
    private RuntimeException failure;
    private Throwable uncaught;

    private Lookup(InstalledPack installed, PackInfo discovered) {
      this.installed = installed;
      this.discovered = discovered;
      worker.setUncaughtExceptionHandler((thread, error) -> uncaught = error);
    }

    private void awaitWorker() {
      try {
        worker.join(2000);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new AssertionError(e);
      }
      assertFalse(worker.isAlive(), "Metadata worker must terminate");
    }
  }

  private static final class ControlledSource implements IAuthoritativePackSource {
    private final AtomicInteger calls = new AtomicInteger();
    private final BlockingQueue<Lookup> requests = new LinkedBlockingQueue<>();
    private final ConcurrentLinkedQueue<Lookup> all = new ConcurrentLinkedQueue<>();
    private volatile boolean closing;

    @Override
    public PackInfo getPackInfo(InstalledPack pack) {
      return resolve(new Lookup(pack, null));
    }

    @Override
    public PackInfo getCompletePackInfo(PackInfo info) {
      return resolve(new Lookup(null, info));
    }

    private PackInfo resolve(Lookup lookup) {
      all.add(lookup);
      calls.incrementAndGet();
      requests.add(lookup);
      try {
        if (!closing && !lookup.release.await(2, TimeUnit.SECONDS)) {
          throw new AssertionError("Test did not release metadata lookup");
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new AssertionError(e);
      }
      if (lookup.failure != null) throw lookup.failure;
      return lookup.result;
    }

    private Lookup next() throws InterruptedException {
      Lookup lookup = requests.poll(2, TimeUnit.SECONDS);
      assertNotNull(lookup, "Expected metadata lookup");
      return lookup;
    }
  }

  private static class OfflinePackSource implements IAuthoritativePackSource {
    @Override
    public PackInfo getPackInfo(InstalledPack pack) {
      return null;
    }

    @Override
    public PackInfo getCompletePackInfo(PackInfo pack) {
      return null;
    }
  }
}
