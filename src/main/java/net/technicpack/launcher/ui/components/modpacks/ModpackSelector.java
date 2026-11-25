/*
 * This file is part of The Technic Launcher Version 3.
 * Copyright ©2015 Syndicate, LLC
 *
 * The Technic Launcher is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * The Technic Launcher  is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with the Technic Launcher.  If not, see <http://www.gnu.org/licenses/>.
 */

package net.technicpack.launcher.ui.components.modpacks;

import static javax.swing.ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER;
import static javax.swing.ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED;

import java.awt.*;
import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.util.*;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.swing.*;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.AbstractDocument;
import javax.swing.text.AttributeSet;
import javax.swing.text.BadLocationException;
import javax.swing.text.DocumentFilter;
import net.technicpack.launcher.ui.LauncherFrame;
import net.technicpack.launcher.ui.UIConstants;
import net.technicpack.launcher.ui.controls.modpacks.FindMoreWidget;
import net.technicpack.launcher.ui.controls.modpacks.ModpackWidget;
import net.technicpack.launchercore.auth.IAuthListener;
import net.technicpack.launchercore.auth.IUserType;
import net.technicpack.launchercore.image.ImageRepository;
import net.technicpack.launchercore.modpacks.*;
import net.technicpack.launchercore.modpacks.sources.IPackSource;
import net.technicpack.launchercore.modpacks.sources.NameFilterPackSource;
import net.technicpack.platform.IPlatformApi;
import net.technicpack.platform.IPlatformSearchApi;
import net.technicpack.platform.PlatformPackInfoRepository;
import net.technicpack.platform.packsources.SearchResultPackSource;
import net.technicpack.platform.packsources.SinglePlatformSource;
import net.technicpack.rest.RestfulAPIException;
import net.technicpack.rest.io.PackInfo;
import net.technicpack.solder.ISolderApi;
import net.technicpack.ui.controls.TintablePanel;
import net.technicpack.ui.controls.WatermarkTextField;
import net.technicpack.ui.controls.borders.RoundBorder;
import net.technicpack.ui.controls.list.SimpleScrollbarUI;
import net.technicpack.ui.lang.IRelocalizableResource;
import net.technicpack.ui.lang.ResourceLoader;
import net.technicpack.utilslib.DesktopUtils;
import net.technicpack.utilslib.Utils;

public class ModpackSelector extends TintablePanel
    implements IModpackContainer, IAuthListener, IRelocalizableResource {
  private static final int MAX_SEARCH_STRING = 90;
  private final transient IPlatformApi platformApi;
  private final transient IPlatformSearchApi platformSearchApi;
  private final transient ISolderApi solderApi;
  private final transient PackLoader packLoader;
  private final transient PlatformPackInfoRepository packInfoRepository;
  private final transient IPackSource technicSolder;
  private final transient ImageRepository<ModpackModel> iconRepo;
  private final FindMoreWidget findMoreWidget;
  private final transient MemoryModpackContainer defaultPacks = new MemoryModpackContainer();
  private final Map<String, ModpackWidget> allModpacks = new HashMap<>();
  private final transient Set<String> clientIdPromptShown = new HashSet<>();
  private final Pattern slugRegex;
  private final Pattern siteRegex;
  private transient ResourceLoader resources;
  private JPanel widgetList;
  private ModpackInfoPanel modpackInfoPanel;
  private LauncherFrame launcherFrame;
  private JTextField filterContents;
  private ModpackWidget selectedWidget;
  private transient PackLoadJob currentLoadJob;
  private Timer currentSearchTimer;
  private String lastFilterContents = "";
  private String findMoreUrl;

  public ModpackSelector(
      ResourceLoader resources,
      PackLoader packLoader,
      IPackSource technicSolder,
      ISolderApi solderApi,
      IPlatformApi platformApi,
      IPlatformSearchApi platformSearchApi,
      ImageRepository<ModpackModel> iconRepo) {
    this.resources = resources;
    this.packLoader = packLoader;
    this.iconRepo = iconRepo;
    this.technicSolder = technicSolder;
    this.platformApi = platformApi;
    this.solderApi = solderApi;
    this.platformSearchApi = platformSearchApi;
    this.packInfoRepository = new PlatformPackInfoRepository(platformApi, solderApi);

    slugRegex = Pattern.compile("^[a-zA-Z0-9-]+$");
    siteRegex = Pattern.compile("^([a-zA-Z0-9-]+)\\.\\d+$");

    findMoreWidget = new FindMoreWidget(resources);
    findMoreWidget.addActionListener(e -> DesktopUtils.browseUrl(findMoreUrl));

    relocalize(resources);
  }

  public void setInfoPanel(ModpackInfoPanel modpackInfoPanel) {
    this.modpackInfoPanel = modpackInfoPanel;
  }

  public void setLauncherFrame(LauncherFrame launcherFrame) {
    this.launcherFrame = launcherFrame;
  }

  public ModpackModel getSelectedPack() {
    if (selectedWidget == null) {
      return null;
    }

    return selectedWidget.getModpack();
  }

  private void initComponents() {
    JScrollPane scrollPane;
    setLayout(new BorderLayout());
    setBackground(UIConstants.COLOR_SELECTOR_BACK);
    setPreferredSize(new Dimension(304, getPreferredSize().height));
    setMaximumSize(getPreferredSize());

    JPanel header = new JPanel();
    header.setLayout(new GridBagLayout());
    header.setBorder(BorderFactory.createEmptyBorder(4, 8, 4, 8));
    header.setBackground(UIConstants.COLOR_SELECTOR_OPTION);
    add(header, BorderLayout.PAGE_START);

    filterContents =
        new WatermarkTextField(
            resources.getString("launcher.packselector.filter.hotfix"),
            UIConstants.COLOR_BLUE_DARKER);
    filterContents.setFont(resources.getFont(ResourceLoader.FONT_OPENSANS, 14));
    filterContents.setBorder(new RoundBorder(UIConstants.COLOR_BUTTON_BLUE, 1, 8));
    filterContents.setForeground(UIConstants.COLOR_BLUE);
    filterContents.setBackground(UIConstants.COLOR_FORM_ELEMENT_INTERNAL);
    filterContents.setSelectedTextColor(Color.black);
    filterContents.setSelectionColor(UIConstants.COLOR_BUTTON_BLUE);
    filterContents.setCaretColor(UIConstants.COLOR_BUTTON_BLUE);
    filterContents.setColumns(20);
    ((AbstractDocument) filterContents.getDocument())
        .setDocumentFilter(
            new DocumentFilter() {
              @Override
              public void insertString(
                  DocumentFilter.FilterBypass fb, int offset, String string, AttributeSet attr)
                  throws BadLocationException {
                if (fb.getDocument().getLength() + string.length() <= MAX_SEARCH_STRING) {
                  fb.insertString(offset, string, attr);
                }
              }

              @Override
              public void replace(
                  DocumentFilter.FilterBypass fb,
                  int offset,
                  int length,
                  String text,
                  AttributeSet attrs)
                  throws BadLocationException {
                int finalTextLength = (fb.getDocument().getLength() - length) + text.length();
                if (finalTextLength > MAX_SEARCH_STRING) {
                  text = text.substring(0, text.length() - (finalTextLength - MAX_SEARCH_STRING));
                }
                fb.replace(offset, length, text, attrs);
              }
            });
    filterContents
        .getDocument()
        .addDocumentListener(
            new DocumentListener() {
              @Override
              public void insertUpdate(DocumentEvent e) {
                detectFilterChanges();
              }

              @Override
              public void removeUpdate(DocumentEvent e) {
                detectFilterChanges();
              }

              @Override
              public void changedUpdate(DocumentEvent e) {
                detectFilterChanges();
              }
            });
    header.add(
        filterContents,
        new GridBagConstraints(
            1,
            0,
            1,
            1,
            1,
            0,
            GridBagConstraints.WEST,
            GridBagConstraints.BOTH,
            new Insets(3, 0, 3, 0),
            0,
            12));

    widgetList = new JPanel();
    widgetList.setOpaque(false);
    widgetList.setLayout(new GridBagLayout());

    scrollPane =
        new JScrollPane(widgetList, VERTICAL_SCROLLBAR_AS_NEEDED, HORIZONTAL_SCROLLBAR_NEVER);
    scrollPane.setOpaque(false);
    scrollPane.setBorder(BorderFactory.createEmptyBorder());
    scrollPane.getViewport().setOpaque(false);
    scrollPane
        .getVerticalScrollBar()
        .setUI(
            new SimpleScrollbarUI(UIConstants.COLOR_SCROLL_TRACK, UIConstants.COLOR_SCROLL_THUMB));
    scrollPane.getVerticalScrollBar().setPreferredSize(new Dimension(10, 0));
    scrollPane.getVerticalScrollBar().setUnitIncrement(12);
    add(scrollPane, BorderLayout.CENTER);

    widgetList.add(
        Box.createHorizontalStrut(294),
        new GridBagConstraints(
            0,
            0,
            1,
            1,
            1,
            0,
            GridBagConstraints.WEST,
            GridBagConstraints.NONE,
            new Insets(0, 0, 0, 0),
            0,
            0));
    widgetList.add(
        Box.createGlue(),
        new GridBagConstraints(
            0,
            1,
            1,
            1,
            1.0,
            1.0,
            GridBagConstraints.WEST,
            GridBagConstraints.BOTH,
            new Insets(0, 0, 0, 0),
            0,
            0));
  }

  @Override
  public void clear() {
    if (selectedWidget != null) {
      selectedWidget.setIsSelected(false);
      selectedWidget = null;
    }
    if (modpackInfoPanel != null) {
      modpackInfoPanel.clearSelection();
    }
    allModpacks.clear();
    rebuildUI();
  }

  @Override
  public void addModpackToContainer(ModpackModel modpack) {
    setTintActive(true);
    addModpackInternal(modpack);
  }

  @Override
  public void replaceModpackInContainer(ModpackModel modpack) {
    if (allModpacks.containsKey(modpack.getName())) {
      addModpackInternal(modpack);
    }
  }

  @Override
  public void refreshComplete() {
    setTintActive(false);

    if (findMoreWidget.getWidgetData().equals(resources.getString("launcher.packselector.api"))) {
      if (allModpacks.isEmpty()) {
        findMoreWidget.setWidgetData(resources.getString("launcher.packselector.badapi"));
        findMoreUrl = "https://www.technicpack.net/";
      } else {
        ModpackWidget firstWidget = firstValidWidget();
        if (firstWidget != null) {
          findMoreUrl = firstWidget.getModpack().getWebSite();
        } else {
          findMoreWidget.setWidgetData(resources.getString("launcher.packselector.badapi"));
          findMoreUrl = "https://www.technicpack.net/";
        }
      }
    }

    if (selectedWidget == null
        || selectedWidget.getModpack() == null
        || !allModpacks.containsKey(selectedWidget.getModpack().getName())) {
      List<ModpackWidget> sortedPacks = sortPacks();
      if (!sortedPacks.isEmpty()) {
        selectWidget(sortedPacks.get(0));
      }
    }
  }

  private List<ModpackWidget> sortPacks() {
    return sortPacks(allModpacks.values());
  }

  static List<ModpackWidget> sortPacks(Collection<ModpackWidget> widgets) {
    List<ModpackWidget> sortedPacks = new LinkedList<>();
    for (ModpackWidget widget : widgets) {
      if (widget != null && widget.getModpack() != null) {
        sortedPacks.add(widget);
      }
    }

    sortedPacks.sort((o1, o2) -> {
      int priorityCompare =
          Integer.compare(o2.getModpack().getPriority(), o1.getModpack().getPriority());
      if (priorityCompare != 0) {
        return priorityCompare;
      } else if (o1.getModpack().getDisplayName() == null
          && o2.getModpack().getDisplayName() == null) {
        return 0;
      } else if (o1.getModpack().getDisplayName() == null) {
        return -1;
      } else if (o2.getModpack().getDisplayName() == null) {
        return 1;
      } else {
        return o1.getModpack()
            .getDisplayName()
            .compareToIgnoreCase(o2.getModpack().getDisplayName());
      }
    });
    return sortedPacks;
  }

  private ModpackWidget firstValidWidget() {
    for (ModpackWidget widget : allModpacks.values()) {
      if (widget != null && widget.getModpack() != null) {
        return widget;
      }
    }
    return null;
  }

  protected void addModpackInternal(ModpackModel modpack) {
    Utils.getLogger()
        .fine(() ->
            "Modpack widget update: pack="
                + modpack.getName()
                + " replacement="
                + allModpacks.containsKey(modpack.getName()));
    final ModpackWidget widget =
        new ModpackWidget(resources, modpack, iconRepo.startImageJob(modpack));

    if (modpack.hasRecommendedUpdate()) {
      widget.setToolTipText(resources.getString("launcher.packselector.updatetip"));
    }
    widget.addActionListener(e -> {
      if (e.getSource() instanceof ModpackWidget) {
        Utils.getLogger().fine(() -> "Modpack clicked: pack=" + widget.getModpack().getName());
        selectWidget((ModpackWidget) e.getSource());
      }
    });

    if (widget.getModpack().isSelected()) {
      selectedWidget = widget;
    }

    if (allModpacks.containsKey(modpack.getName())
        && allModpacks.get(modpack.getName()).isSelected()) {
      selectedWidget = widget;
    }

    allModpacks.put(modpack.getName(), widget);

    rebuildUI();

    if (selectedWidget != null) {
      SwingUtilities.invokeLater(() -> {
        if (widget == selectedWidget) {
          selectWidget(widget);
        } else if (selectedWidget != null) {
          selectedWidget.scrollRectToVisible(new Rectangle(selectedWidget.getSize()));
        }
      });
    }
  }

  protected void selectWidget(ModpackWidget widget) {
    Utils.getLogger()
        .fine(() ->
            "Modpack selected: pack="
                + widget.getModpack().getName()
                + " previous="
                + (selectedWidget == null ? "none" : selectedWidget.getModpack().getName()));
    if (selectedWidget != null) {
      selectedWidget.setIsSelected(false);
    }
    selectedWidget = widget;
    selectedWidget.setIsSelected(true);
    selectedWidget.getModpack().select();
    selectedWidget.scrollRectToVisible(new Rectangle(selectedWidget.getSize()));

    if (modpackInfoPanel != null) {
      modpackInfoPanel.setModpack(widget.getModpack());
    }

    final ModpackWidget refreshWidget = selectedWidget;
    Thread thread =
        new Thread("Modpack redownload " + selectedWidget.getModpack().getDisplayName()) {
          @Override
          public void run() {
            try {
              updatePackInfoFromNetwork(refreshWidget.getModpack(), false);

              SwingUtilities.invokeLater(() -> {
                Utils.getLogger()
                    .fine(() ->
                        "Modpack refresh UI update: pack="
                            + refreshWidget.getModpack().getName()
                            + " selected="
                            + (refreshWidget == selectedWidget));
                if (modpackInfoPanel != null) {
                  modpackInfoPanel.setModpackIfSame(refreshWidget.getModpack());
                }

                maybePromptForClientId(refreshWidget);

                if (refreshWidget.getModpack().hasRecommendedUpdate()) {
                  refreshWidget.setToolTipText(
                      resources.getString("launcher.packselector.updatetip"));
                } else {
                  refreshWidget.setToolTipText(null);
                }

                iconRepo.refreshRetry(refreshWidget.getModpack());
                refreshWidget.updateFromPack(iconRepo.startImageJob(refreshWidget.getModpack()));

                SwingUtilities.invokeLater(() -> {
                  revalidate();
                  repaint();
                });
              });

            } catch (RestfulAPIException e) {
              e.printStackTrace();
            }
          }
        };
    thread.start();
  }

  /**
   * Re-fetches platform and Solder info for the given modpack and applies it to the model. Runs
   * network I/O; never call on the EDT.
   */
  private void updatePackInfoFromNetwork(ModpackModel modpack, boolean invalidateSolderCache)
      throws RestfulAPIException {
    PackInfo info = packInfoRepository.refreshPackInfo(modpack.getName(), invalidateSolderCache);
    if (info != null) modpack.setPackInfo(info);
  }

  /**
   * Called after a modpack's send-client-ID setting changed. Drops the pack's Solder caches,
   * re-fetches its info with the new setting, then runs {@code onRefreshed} on the EDT.
   *
   * <p>Deliberately does not repaint the info panel itself: when this is triggered from the modal
   * Modpack Options dialog, repainting a child of the tinted central panel would punch a bright
   * hole in the dimming overlay (the overlay is only redrawn when the panel itself repaints). The
   * caller decides via {@code onRefreshed} whether a view refresh is safe.
   */
  public void onSendClientIdChanged(ModpackModel modpack, Runnable onRefreshed) {
    Thread thread =
        new Thread("Client ID refresh " + modpack.getDisplayName()) {
          @Override
          public void run() {
            try {
              updatePackInfoFromNetwork(modpack, true);
            } catch (RestfulAPIException e) {
              e.printStackTrace();
            }

            if (onRefreshed != null) {
              SwingUtilities.invokeLater(onRefreshed);
            }
          }
        };
    thread.start();
  }

  /**
   * Suggests enabling the per-pack client ID when a Solder pack reports zero builds — the symptom
   * of private builds gated on a recognized client ID. Asked at most once per pack per session;
   * runs on the EDT.
   */
  private void maybePromptForClientId(ModpackWidget widget) {
    // Only prompt for the pack the user is currently looking at
    if (widget != selectedWidget) {
      return;
    }

    ModpackModel modpack = widget.getModpack();
    PackInfo packInfo = modpack.getPackInfo();

    if (packInfo == null || !packInfo.hasSolder() || modpack.isSendClientId()) {
      return;
    }

    List<String> builds = packInfo.getBuilds();
    if (builds != null && !builds.isEmpty()) {
      return;
    }

    String slug = modpack.getName();
    // add() returns false when already present — covers both "declined" and "already asked"
    if (slug == null || !clientIdPromptShown.add(slug)) {
      return;
    }

    int result =
        JOptionPane.showConfirmDialog(
            this,
            resources.getString("modpackselector.clientid.prompttext"),
            resources.getString("modpackselector.clientid.prompttitle"),
            JOptionPane.YES_NO_OPTION,
            JOptionPane.QUESTION_MESSAGE);

    if (result == JOptionPane.YES_OPTION) {
      modpack.setSendClientId(true);
      // No modal is open here, so refreshing the info panel to show revealed builds is safe
      onSendClientIdChanged(
          modpack,
          () -> {
            if (modpackInfoPanel != null) {
              modpackInfoPanel.setModpackIfSame(modpack);
            }
          });
    }
  }

  protected void rebuildUI() {
    if (!SwingUtilities.isEventDispatchThread()) {
      SwingUtilities.invokeLater(this::rebuildUI);
      return;
    }

    GridBagConstraints constraints =
        new GridBagConstraints(
            0,
            0,
            1,
            1,
            1.0,
            0.0,
            GridBagConstraints.WEST,
            GridBagConstraints.HORIZONTAL,
            new Insets(0, 0, 0, 0),
            0,
            0);

    widgetList.removeAll();

    List<ModpackWidget> sortedPacks = sortPacks();

    for (ModpackWidget sortedPack : sortedPacks) {
      widgetList.add(sortedPack, constraints);
      constraints.gridy++;
    }

    if (filterContents.getText().length() >= 3) {
      widgetList.add(findMoreWidget, constraints);
    }

    widgetList.add(Box.createHorizontalStrut(294), constraints);
    constraints.gridy++;

    constraints.weighty = 1.0;
    widgetList.add(Box.createGlue(), constraints);

    revalidate();
    repaint();
  }

  @Override
  public void userChanged(IUserType user) {
    if (!filterContents.getText().isEmpty()) {
      filterContents.setText("");
    } else {
      detectFilterChanges();
    }

    if (user != null) {
      ArrayList<IPackSource> sources = new ArrayList<>(1);
      sources.add(technicSolder);
      defaultPacks.addPassthroughContainer(this);
      packLoader.createRepositoryLoadJob(defaultPacks, sources, null, true);
    }
  }

  public void forceRefresh() {
    Utils.getLogger().fine("Modpack list reload: reason=force-refresh");
    lastFilterContents =
        "THIS IS A TERRIBLE HACK I'M BASICALLY FORCING A REFRESH BUT WITHOUT DOING ANY WORK";
    defaultPacks.clear();
    detectFilterChanges();
    ArrayList<IPackSource> sources = new ArrayList<>(1);
    sources.add(technicSolder);
    packLoader.createRepositoryLoadJob(defaultPacks, sources, null, true);
  }

  public void setFilter(String text) {
    filterContents.setText(text);
    detectFilterChanges();

    if (this.launcherFrame != null) {
      this.launcherFrame.selectTab(LauncherFrame.TAB_MODPACKS);
    }
  }

  protected void detectFilterChanges() {
    cancelJob();

    if (filterContents.getText().length() >= 3) {
      loadNewJob(filterContents.getText());
    } else if (lastFilterContents.length() >= 3) {
      clear();
      defaultPacks.addPassthroughContainer(this);
      for (ModpackModel modpack : defaultPacks.getModpacks()) {
        addModpackToContainer(modpack);
      }
      refreshComplete();
    }

    lastFilterContents = filterContents.getText();
  }

  private void loadNewJob(final String searchText) {
    setTintActive(true);
    defaultPacks.removePassthroughContainer(this);

    currentSearchTimer =
        new Timer(
            500,
            event -> {
              String localSearchTag = searchText.trim();

              String localSearchUrl = searchText.trim();
              //noinspection HttpUrlsUsage
              if (!localSearchUrl.startsWith("http://") && !localSearchUrl.startsWith("https://")) {
                localSearchUrl = "https://" + localSearchTag;
              }

              try {
                URI uri = new URI(localSearchUrl);
                String host = uri.getHost();
                String scheme = uri.getScheme();
                if (host != null
                    && scheme != null
                    && (scheme.equals("http") || scheme.equals("https"))
                    && (host.equals("www.technicpack.net")
                        || host.equals("technicpack.net")
                        || host.equals("api.technicpack.net"))) {
                  String path = uri.getPath();
                  if (path.startsWith("/")) {
                    path = path.substring(1);
                  }
                  if (path.endsWith("/")) {
                    path = path.substring(0, path.length() - 1);
                  }
                  String[] fragments = path.split("/");

                  if ((fragments.length == 2 && fragments[0].equals("modpack"))
                      || (fragments.length == 3
                          && fragments[0].equals("api")
                          && fragments[1].equals("modpack"))) {
                    String slug = fragments[fragments.length - 1];

                    Matcher siteMatcher = siteRegex.matcher(slug);
                    if (siteMatcher.find()) {
                      slug = siteMatcher.group(1);
                    }

                    Matcher slugMatcher = slugRegex.matcher(slug);
                    if (slugMatcher.find()) {
                      findMoreUrl = localSearchUrl;
                      findMoreWidget.setWidgetData(
                          resources.getString("launcher.packselector.api"));
                      ArrayList<IPackSource> source = new ArrayList<>(1);
                      source.add(new SinglePlatformSource(platformApi, solderApi, slug));
                      currentLoadJob =
                          packLoader.createRepositoryLoadJob(
                              ModpackSelector.this, source, null, false);
                      return;
                    }
                  }
                }
              } catch (URISyntaxException e) {
                // It wasn't a valid URI which is actually fine.
              }

              String encodedSearch = filterContents.getText();
              try {
                encodedSearch = URLEncoder.encode(encodedSearch, "UTF-8");
              } catch (UnsupportedEncodingException ignored) {
                // This will never happen, UTF-8 is always supported
              }
              findMoreUrl = "https://www.technicpack.net/modpacks?q=" + encodedSearch;
              findMoreWidget.setWidgetData(resources.getString("launcher.packselector.more"));

              ArrayList<IPackSource> sources = new ArrayList<>(2);
              sources.add(new NameFilterPackSource(defaultPacks, localSearchTag));
              sources.add(new SearchResultPackSource(platformSearchApi, localSearchTag));
              currentLoadJob =
                  packLoader.createRepositoryLoadJob(ModpackSelector.this, sources, null, false);
            });
    currentSearchTimer.setRepeats(false);
    currentSearchTimer.start();
  }

  private void cancelJob() {
    if (currentLoadJob != null) {
      currentLoadJob.cancel();
    }

    if (currentSearchTimer != null) {
      currentSearchTimer.stop();
    }
  }

  @Override
  public void relocalize(ResourceLoader loader) {
    this.resources = loader;
    this.resources.registerResource(this);

    this.setOverIcon(resources.getIcon("loader.gif"));
    this.setTintActive(true);

    // Wipe controls
    removeAll();
    this.setLayout(null);

    initComponents();

    SwingUtilities.invokeLater(() -> {
      invalidate();
      repaint();
    });
  }
}
