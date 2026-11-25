package net.technicpack.launcher.ui.components.modpacks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import net.technicpack.launcher.io.InstalledPackStore;
import net.technicpack.launcher.io.LauncherFileSystem;
import net.technicpack.launcher.io.UserStore;
import net.technicpack.launcher.ui.controls.modpacks.ModpackWidget;
import net.technicpack.launchercore.auth.IUserType;
import net.technicpack.launchercore.auth.UserModel;
import net.technicpack.launchercore.image.IImageMapper;
import net.technicpack.launchercore.image.ImageJob;
import net.technicpack.launchercore.image.ImageRepository;
import net.technicpack.launchercore.modpacks.IModpackContainer;
import net.technicpack.launchercore.modpacks.ModpackModel;
import net.technicpack.launchercore.modpacks.PackLoadJob;
import net.technicpack.launchercore.modpacks.PackLoader;
import net.technicpack.launchercore.modpacks.sources.IModpackTagBuilder;
import net.technicpack.launchercore.modpacks.sources.IPackSource;
import net.technicpack.minecraftcore.microsoft.auth.MicrosoftUser;
import net.technicpack.platform.PlatformPackInfoRepository;
import net.technicpack.platform.http.HttpPlatformApi;
import net.technicpack.platform.io.PlatformPackInfo;
import net.technicpack.rest.io.PackInfo;
import net.technicpack.ui.lang.ResourceLoader;
import net.technicpack.utilslib.Utils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ModpackSelectorRefreshTest {
  @TempDir Path tempDir;
  private final AtomicInteger catalogLoads = new AtomicInteger();
  private final Map<String, AtomicInteger> metadataLoads = new ConcurrentHashMap<>();
  private final Set<Thread> metadataThreads = ConcurrentHashMap.newKeySet();
  private final BlockingQueue<String> refreshedPacks = new LinkedBlockingQueue<>();
  private volatile List<PackInfo> catalog = List.of(pack("alpha"), pack("beta"));
  private final IUserType user =
      new MicrosoftUser("00000000000000000000000000000000", "OfflinePlayer");
  private ModpackSelector selector;
  private UserModel users;

  @BeforeEach
  void setUp() throws Exception {
    LauncherFileSystem files = new LauncherFileSystem(tempDir.resolve("launcher"));
    InstalledPackStore packs = new InstalledPackStore(tempDir.resolve("installedpacks.json"));
    packs.setSelectedSlug("beta");
    HttpPlatformApi platform =
        new HttpPlatformApi("", "0") {
          @Override
          public PlatformPackInfo getPlatformPackInfo(String slug) {
            metadataThreads.add(Thread.currentThread());
            metadataLoads.computeIfAbsent(slug, key -> new AtomicInteger()).incrementAndGet();
            return pack(slug);
          }
        };
    PlatformPackInfoRepository repository = new PlatformPackInfoRepository(platform, null);
    PackLoader loader =
        new PackLoader(files, packs, repository) {
          @Override
          public PackLoadJob createRepositoryLoadJob(
              IModpackContainer container,
              Collection<IPackSource> sources,
              IModpackTagBuilder tags,
              boolean loadRepository) {
            PackLoadJob job =
                new PackLoadJob(files, packs, repository, sources, container, tags, loadRepository);
            // Finish local discovery before returning; the real job still queues UI updates on EDT.
            job.run();
            return job;
          }
        };
    IPackSource source =
        new IPackSource() {
          @Override
          public String getSourceName() {
            return "Local test catalog";
          }

          @Override
          public Collection<PackInfo> getPublicPacks() {
            catalogLoads.incrementAndGet();
            return catalog;
          }

          @Override
          public int getPriority(PackInfo info) {
            return 0;
          }
        };
    SwingUtilities.invokeAndWait(() -> {
      ResourceLoader resources =
          new ResourceLoader(null, "net", "technicpack", "launcher", "resources");
      resources.setSupportedLanguages(new Locale[] {Locale.ENGLISH});
      resources.setLocale(Locale.ENGLISH);
      selector = new ModpackSelector(resources, loader, source, null, platform, null, images());
      users = new UserModel(UserStore.load(tempDir.resolve("users.json")), null);
      users.addAuthListener(selector);
      // LauncherMain registers the selector before the frame. Keep the frame's reload here
      // without constructing its unrelated login, installer, and window dependencies.
      users.addAuthListener(changedUser -> {
        if (changedUser != null) selector.forceRefresh();
      });
    });
  }

  @AfterEach
  void finishRefreshes() throws Exception {
    SwingUtilities.invokeAndWait(() -> selector.userChanged(null));
    SwingUtilities.invokeAndWait(() -> {});
    for (Thread thread : metadataThreads) {
      thread.join(2000);
      assertFalse(thread.isAlive(), "Metadata worker must finish before test teardown");
    }
    SwingUtilities.invokeAndWait(() -> {});
  }

  @Test
  void signInLoadsCatalogOnceAndClicksOnlyRefreshSelectedPack() throws Exception {
    signIn();
    assertEquals(1, catalogLoads.get());
    assertVisiblePacks("alpha", "beta");
    assertEquals(1, requests("beta"));
    assertEquals(0, requests("alpha"));

    click("alpha");
    assertEquals(1, catalogLoads.get());
    assertEquals(1, requests("alpha"));
    assertEquals(1, requests("beta"));

    click("beta");
    assertEquals(1, catalogLoads.get());
    assertEquals(1, requests("alpha"));
    assertEquals(2, requests("beta"));
  }

  @Test
  void reloginClearsSearchAndReplacesOldCatalogWithOneLoad() throws Exception {
    signIn();
    SwingUtilities.invokeAndWait(() -> {
      selector.setFilter("alpha");
      users.setCurrentUser(null);
      assertEquals("", components(selector, JTextField.class).getFirst().getText());
      assertEquals(1, catalogLoads.get(), "Logout must not start another catalog load");
      catalog = List.of(pack("beta"), pack("gamma"));
      users.setCurrentUser(user);
    });
    awaitRefresh("beta");
    assertEquals(2, catalogLoads.get());
    assertVisiblePacks("beta", "gamma");
  }

  @Test
  void explicitRefreshReplacesCatalogAndRestoresSelection() throws Exception {
    signIn();
    SwingUtilities.invokeAndWait(() -> {
      catalog = List.of(pack("beta"), pack("delta"));
      selector.forceRefresh();
    });
    awaitRefresh("beta");
    assertEquals(2, catalogLoads.get());
    assertVisiblePacks("beta", "delta");
  }

  private void signIn() throws Exception {
    SwingUtilities.invokeAndWait(() -> users.setCurrentUser(user));
    awaitRefresh("beta");
  }

  private void click(String slug) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      ModpackWidget widget =
          components(selector, ModpackWidget.class).stream()
              .filter(candidate -> candidate.getModpack().getName().equals(slug))
              .findFirst()
              .orElseThrow();
      widget.doClick(0);
    });
    awaitRefresh(slug);
  }

  private void awaitRefresh(String slug) throws Exception {
    assertEquals(slug, refreshedPacks.poll(2, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(slug, selector.getSelectedPack().getName());
      assertFalse(selector.getSelectedPack().isLocalOnly());
      assertEquals(List.of("1"), selector.getSelectedPack().getBuilds());
    });
  }

  private void assertVisiblePacks(String... slugs) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      List<ModpackWidget> widgets = components(selector, ModpackWidget.class);
      assertEquals(
          List.of(slugs), widgets.stream().map(widget -> widget.getModpack().getName()).toList());
      assertTrue(widgets.stream().anyMatch(ModpackWidget::isSelected));
    });
  }

  private int requests(String slug) {
    AtomicInteger count = metadataLoads.get(slug);
    return count == null ? 0 : count.get();
  }

  private static PlatformPackInfo pack(String slug) {
    return Utils.getGson()
        .fromJson(
            "{\"name\":\""
                + slug
                + "\",\"displayName\":\""
                + slug
                + "\",\"version\":\"1\",\"minecraft\":\"1.12.2\"}",
            PlatformPackInfo.class);
  }

  private static <T extends Component> List<T> components(Container parent, Class<T> type) {
    List<T> matches = new ArrayList<>();
    for (Component child : parent.getComponents()) {
      if (type.isInstance(child)) matches.add(type.cast(child));
      if (child instanceof Container container) matches.addAll(components(container, type));
    }
    return matches;
  }

  private ImageRepository<ModpackModel> images() {
    IImageMapper<ModpackModel> mapper =
        new IImageMapper<>() {
          @Override
          public boolean shouldDownloadImage(ModpackModel key) {
            return false;
          }

          @Override
          public File getImageLocation(ModpackModel key) {
            return null;
          }

          @Override
          public BufferedImage getDefaultImage() {
            return new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
          }
        };
    ImageJob<ModpackModel> image = new ImageJob<>(mapper, null);
    return new ImageRepository<>(mapper, null) {
      @Override
      public ImageJob<ModpackModel> startImageJob(ModpackModel key) {
        return image;
      }

      @Override
      public void refreshRetry(ModpackModel key) {
        refreshedPacks.add(key.getName());
      }
    };
  }
}
