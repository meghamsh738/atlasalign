package org.atlasalign.plugin.review;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.ForkJoinPool;
import java.util.function.Consumer;
import javax.swing.AbstractAction;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JToggleButton;
import javax.swing.JTree;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.event.TreeExpansionEvent;
import javax.swing.event.TreeExpansionListener;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeCellRenderer;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;
import org.atlasalign.atlas.AtlasRegion;
import org.atlasalign.atlas.AtlasRegionIndex;

/** Searchable browser for the complete, verified Allen structure hierarchy. */
public final class AtlasGuideBrowser extends JPanel {

    private static final int MAX_SUGGESTIONS = 20;
    private static final int MAX_RECENTS = 20;
    private static final int SEARCH_DELAY_MILLIS = 120;
    private static final Object ROOT_LABEL = "Allen Mouse Brain";

    private final javax.swing.JTextField query = new javax.swing.JTextField() {
        @Override
        public void scrollRectToVisible(final java.awt.Rectangle rectangle) {
            if (isFocusOwner()) {
                super.scrollRectToVisible(rectangle);
            }
        }
    };
    private final JList<AtlasRegion> suggestions = new JList<>(
            new DefaultListModel<>());
    private final JTree tree = new JTree(new DefaultTreeModel(
            new DefaultMutableTreeNode(ROOT_LABEL)));
    private final JScrollPane suggestionScroll = new JScrollPane(suggestions);
    private final JScrollPane results = new JScrollPane(tree);
    private final JLabel hint = new JLabel("Type a name or acronym, or browse the hierarchy");
    private final JLabel selectionStatus = new JLabel(" ");
    private final JToggleButton browse = new JToggleButton("Browse hierarchy");
    private final JComboBox<RegionScope> scope = new JComboBox<>(RegionScope.values());
    private final javax.swing.JCheckBox presentOnly =
            new javax.swing.JCheckBox("Present on slice");
    private final JButton favorite = new JButton("☆ Favourite");
    private final List<AtlasRegion> regions;
    private final Consumer<String> activate;
    private final Executor backgroundExecutor;
    private final Timer searchDebounce;

    private final Set<Integer> favoriteRegionIds = new LinkedHashSet<>();
    private final List<Integer> recentRegionIds = new ArrayList<>();
    private final Set<Integer> expandedRegionIds = new LinkedHashSet<>();
    private final Set<Integer> collapsedWhileSearching = new HashSet<>();

    private AtlasRegionIndex regionIndex;
    private Set<Integer> planePresentRegionIds;
    private Set<Integer> planePresentAndAncestors;
    private Set<Integer> expandedBeforeSearch = Set.of();
    private Map<Integer, DefaultMutableTreeNode> displayedNodes = Map.of();
    private Integer selectedRegionId;
    private Integer highlightedRegionId;
    private long viewGeneration;
    private boolean queryActive;
    private boolean applyingView;
    private boolean synchronizingSelection;
    private Runnable preferenceChangeListener = () -> { };

    AtlasGuideBrowser(
            final List<AtlasRegion> regions,
            final Consumer<String> activate) {
        this(regions, activate, ForkJoinPool.commonPool());
    }

    /** Package-private executor seam keeps hierarchy work off the EDT in production. */
    AtlasGuideBrowser(
            final List<AtlasRegion> regions,
            final Consumer<String> activate,
            final Executor backgroundExecutor) {
        super(new BorderLayout(3, 3));
        this.regions = List.copyOf(Objects.requireNonNull(regions, "regions"));
        this.activate = Objects.requireNonNull(activate, "activate");
        this.backgroundExecutor = Objects.requireNonNull(
                backgroundExecutor, "backgroundExecutor");
        query.setName("atlasGuideLiveSearch");
        query.setToolTipText(
                "Search all Allen structures by acronym, full name, or parent structure");
        tree.setName("atlasGuideHierarchy");
        tree.setRootVisible(false);
        tree.setShowsRootHandles(true);
        tree.getSelectionModel().setSelectionMode(
                javax.swing.tree.TreeSelectionModel.SINGLE_TREE_SELECTION);
        tree.setCellRenderer(new RegionTreeRenderer());
        suggestions.setName("atlasGuideSuggestions");
        suggestions.setSelectionMode(javax.swing.ListSelectionModel.SINGLE_SELECTION);
        suggestions.setVisibleRowCount(3);
        suggestions.setCellRenderer(new RegionListRenderer());
        suggestionScroll.setPreferredSize(new Dimension(280, 78));
        suggestionScroll.setMinimumSize(new Dimension(180, 46));
        results.setPreferredSize(new Dimension(280, 150));
        browse.setToolTipText("Show the Allen structure hierarchy");
        scope.setName("atlasGuideScope");
        scope.setToolTipText(
                "Browse every region, favourites, or recently activated regions");
        presentOnly.setName("atlasGuidePresentOnly");
        presentOnly.setToolTipText(
                "Limit results to structures with a labelled region on the current atlas slice");
        presentOnly.setEnabled(false);
        favorite.setName("atlasGuideFavoriteSelected");
        favorite.setToolTipText(
                "Add or remove the highlighted structure from favourites");
        favorite.setEnabled(false);
        selectionStatus.setName("atlasGuideSelectionStatus");
        hint.setName("atlasGuideHint");

        final JPanel searchRow = new JPanel(new BorderLayout(3, 0));
        searchRow.add(query, BorderLayout.CENTER);
        searchRow.add(browse, BorderLayout.EAST);
        final JPanel filterRow = new JPanel(new BorderLayout(4, 3));
        final JPanel scopeRow = new JPanel(new BorderLayout(4, 0));
        scopeRow.add(scope, BorderLayout.WEST);
        scopeRow.add(presentOnly, BorderLayout.CENTER);
        filterRow.add(scopeRow, BorderLayout.NORTH);
        filterRow.add(favorite, BorderLayout.SOUTH);
        final JPanel header = new JPanel(new BorderLayout(2, 3));
        header.add(searchRow, BorderLayout.NORTH);
        header.add(filterRow, BorderLayout.SOUTH);
        add(header, BorderLayout.NORTH);

        final JPanel center = new JPanel(new BorderLayout(2, 2));
        center.add(suggestionScroll, BorderLayout.NORTH);
        center.add(results, BorderLayout.CENTER);
        add(center, BorderLayout.CENTER);
        final JPanel footer = new JPanel(new BorderLayout(2, 1));
        footer.add(hint, BorderLayout.NORTH);
        footer.add(selectionStatus, BorderLayout.SOUTH);
        add(footer, BorderLayout.SOUTH);

        suggestionScroll.setVisible(false);
        results.setVisible(false);
        searchDebounce = new Timer(SEARCH_DELAY_MILLIS,
                event -> rebuildCurrentView());
        searchDebounce.setRepeats(false);

        query.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(final DocumentEvent event) {
                queryChanged();
            }
            @Override public void removeUpdate(final DocumentEvent event) {
                queryChanged();
            }
            @Override public void changedUpdate(final DocumentEvent event) {
                queryChanged();
            }
        });
        browse.addActionListener(event -> updateVisibility());
        scope.addActionListener(event -> rebuildCurrentView());
        presentOnly.addActionListener(event -> rebuildCurrentView());
        favorite.addActionListener(event -> toggleFavorite());

        tree.addTreeSelectionListener(event -> {
            if (applyingView || synchronizingSelection) {
                return;
            }
            final Object selected = tree.getLastSelectedPathComponent();
            if (selected instanceof DefaultMutableTreeNode node
                    && node.getUserObject() instanceof AtlasRegion region) {
                setHighlightedRegion(region.id(), false);
                activate(region);
            }
        });
        tree.addTreeExpansionListener(new TreeExpansionListener() {
            @Override public void treeExpanded(final TreeExpansionEvent event) {
                updateExpansion(event.getPath(), true);
            }
            @Override public void treeCollapsed(final TreeExpansionEvent event) {
                updateExpansion(event.getPath(), false);
            }
        });
        suggestions.addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting()
                    && !synchronizingSelection
                    && suggestions.getSelectedValue() != null) {
                setHighlightedRegion(
                        suggestions.getSelectedValue().id(), true);
            }
        });
        suggestions.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(final MouseEvent event) {
                if (event.getClickCount() == 1) {
                    activate(suggestions.getSelectedValue());
                }
            }
        });
        installKeyboardActions();
        updateVisibility();
        buildIndexInBackground();
    }

    @Override
    public void setEnabled(final boolean enabled) {
        super.setEnabled(enabled);
        if (query != null) query.setEnabled(enabled);
        if (tree != null) tree.setEnabled(enabled);
        if (suggestions != null) suggestions.setEnabled(enabled);
        if (browse != null) browse.setEnabled(enabled);
        if (scope != null) scope.setEnabled(enabled);
        if (presentOnly != null) presentOnly.setEnabled(
                enabled && planePresentRegionIds != null);
        if (favorite != null) favorite.setEnabled(
                enabled && activeRegionId() != null);
    }

    @Override
    public Dimension getMaximumSize() {
        return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
    }

    public void setPlanePresentRegionIds(final Set<Integer> regionIds) {
        if (!SwingUtilities.isEventDispatchThread()) {
            final Set<Integer> snapshot = regionIds == null
                    ? null : Set.copyOf(regionIds);
            SwingUtilities.invokeLater(
                    () -> setPlanePresentRegionIds(snapshot));
            return;
        }
        planePresentRegionIds = regionIds == null
                ? null : validatedIds(regionIds, "regionIds");
        planePresentAndAncestors = null;
        if (planePresentRegionIds == null) {
            presentOnly.setSelected(false);
        }
        presentOnly.setEnabled(isEnabled() && planePresentRegionIds != null);
        rebuildCurrentView();
        updateSelectionStatus();
    }

    /** Mirrors a guide or canvas inspection selection without activating it. */
    public void setSelectedRegionId(final Integer regionId) {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(() -> setSelectedRegionId(regionId));
            return;
        }
        selectedRegionId = regionId != null && !containsRegion(regionId) ? null : regionId;
        highlightedRegionId = selectedRegionId;
        synchronizeSelectionToViews();
        updateSelectionStatus();
        updateFavoriteButton();
    }

    public Set<Integer> favoriteRegionIds() {
        return Set.copyOf(favoriteRegionIds);
    }

    /** Search without silently changing the active guide. The user chooses a verified result. */
    public void searchFor(final String text) {
        query.setText(java.util.Objects.requireNonNull(text));
        query.requestFocusInWindow();
    }

    public List<Integer> recentRegionIds() {
        return List.copyOf(recentRegionIds);
    }

    public PreferenceSnapshot preferenceSnapshot() {
        return new PreferenceSnapshot(favoriteRegionIds, recentRegionIds);
    }

    /** Installs the project-state listener used to persist browser preferences. */
    public void setPreferenceChangeListener(final Runnable listener) {
        Objects.requireNonNull(listener, "listener");
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(() -> setPreferenceChangeListener(listener));
            return;
        }
        preferenceChangeListener = listener;
    }

    /** Restores the browser's user-local favourites and recency order. */
    public void restorePreferences(final PreferenceSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(() -> restorePreferences(snapshot));
            return;
        }
        favoriteRegionIds.clear();
        for (final int id : snapshot.favoriteRegionIds()) {
            if (containsRegion(id)) {
                favoriteRegionIds.add(id);
            }
        }
        recentRegionIds.clear();
        for (final int id : snapshot.recentRegionIds()) {
            if (containsRegion(id) && !recentRegionIds.contains(id)) {
                recentRegionIds.add(id);
                if (recentRegionIds.size() == MAX_RECENTS) {
                    break;
                }
            }
        }
        updateFavoriteButton();
        rebuildCurrentView();
    }

    private void buildIndexInBackground() {
        final List<AtlasRegion> source = regions;
        try {
            backgroundExecutor.execute(() -> {
                try {
                    final AtlasRegionIndex built = new AtlasRegionIndex(source);
                    SwingUtilities.invokeLater(() -> {
                        regionIndex = built;
                        if (selectedRegionId != null && !containsRegion(selectedRegionId))
                            selectedRegionId = highlightedRegionId = null;
                        updateVisibility();
                        rebuildCurrentView();
                        synchronizeSelectionToViews();
                        updateSelectionStatus();
                        updateFavoriteButton();
                    });
                } catch (final RuntimeException error) {
                    SwingUtilities.invokeLater(() -> {
                        hint.setText("Could not load the verified Allen hierarchy");
                        selectionStatus.setText(error.getMessage());
                    });
                }
            });
        } catch (final RuntimeException error) {
            hint.setText("Could not start the Allen hierarchy browser");
            selectionStatus.setText(error.getMessage());
        }
    }

    private void queryChanged() {
        final boolean nextQueryActive = !query.getText().isBlank();
        if (nextQueryActive && !queryActive) {
            expandedBeforeSearch = Set.copyOf(expandedRegionIds);
            collapsedWhileSearching.clear();
        } else if (!nextQueryActive && queryActive) {
            expandedRegionIds.clear();
            expandedRegionIds.addAll(expandedBeforeSearch);
            collapsedWhileSearching.clear();
        }
        queryActive = nextQueryActive;
        viewGeneration++;
        final DefaultListModel<AtlasRegion> listModel =
                (DefaultListModel<AtlasRegion>) suggestions.getModel();
        listModel.clear();
        hint.setText("Searching the verified hierarchy…");
        results.setEnabled(false);
        tree.setEnabled(false);
        suggestionScroll.setEnabled(false);
        suggestions.setEnabled(false);
        updateVisibility();
        searchDebounce.restart();
    }

    private void updateVisibility() {
        final boolean hasQuery = !query.getText().isBlank();
        suggestionScroll.setVisible(hasQuery);
        results.setVisible(hasQuery || browse.isSelected());
        revalidate();
        repaint();
    }

    private void rebuildCurrentView() {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(this::rebuildCurrentView);
            return;
        }
        searchDebounce.stop();
        final AtlasRegionIndex index = regionIndex;
        if (index == null) {
            hint.setText("Loading verified Allen hierarchy…");
            return;
        }
        final BrowserRequest request = new BrowserRequest(
                ++viewGeneration,
                query.getText().trim(),
                (RegionScope) scope.getSelectedItem(),
                Set.copyOf(favoriteRegionIds),
                List.copyOf(recentRegionIds),
                planePresentRegionIds == null
                        ? null : Set.copyOf(planePresentRegionIds),
                presentOnly.isSelected(),
                Set.copyOf(collapsedWhileSearching));
        hint.setText("Searching the verified hierarchy…");
        results.setEnabled(false);
        tree.setEnabled(false);
        suggestionScroll.setEnabled(false);
        suggestions.setEnabled(false);
        try {
            backgroundExecutor.execute(() -> {
                final BrowserView view;
                try {
                    view = buildView(index, request);
                } catch (final RuntimeException error) {
                    SwingUtilities.invokeLater(() -> {
                        if (request.generation() == viewGeneration) {
                            hint.setText("Could not search the Allen hierarchy");
                            selectionStatus.setText(error.getMessage());
                        }
                    });
                    return;
                }
                SwingUtilities.invokeLater(() -> applyView(request, view));
            });
        } catch (final RuntimeException error) {
            hint.setText("Could not start the Allen hierarchy search");
            selectionStatus.setText(error.getMessage());
        }
    }

    private BrowserView buildView(
            final AtlasRegionIndex index,
            final BrowserRequest request) {
        final Set<Integer> presentAndAncestors =
                presentAndAncestors(index, request.planePresentRegionIds());
        final List<AtlasRegion> matched = request.query().isEmpty()
                ? List.of()
                : index.search(request.query(), index.regions().size()).stream()
                        .filter(region -> matchesScope(region.id(), request))
                        .filter(region -> matchesPresence(region.id(), request,
                                presentAndAncestors))
                        .toList();
        final List<AtlasRegion> suggestions = matched.stream()
                .limit(MAX_SUGGESTIONS)
                .toList();
        final Set<Integer> visibleIds = new HashSet<>();
        if (request.query().isEmpty()) {
            if (request.scope() == RegionScope.ALL) {
                for (final AtlasRegion region : index.regions()) {
                    if (matchesPresence(region.id(), request,
                            presentAndAncestors)) {
                        visibleIds.add(region.id());
                    }
                }
            } else {
                final Set<Integer> roots = request.scope() == RegionScope.FAVORITES
                        ? request.favoriteRegionIds()
                        : new LinkedHashSet<>(request.recentRegionIds());
                for (final int rootId : roots) {
                    if (!matchesPresence(rootId, request, presentAndAncestors)) {
                        continue;
                    }
                    for (final int descendantId : index.metadata(rootId)
                            .subtreeRegionIds()) {
                        if (matchesPresence(descendantId, request,
                                presentAndAncestors)) {
                            visibleIds.add(descendantId);
                        }
                    }
                }
            }
        } else {
            matched.forEach(region -> visibleIds.add(region.id()));
        }
        final Set<Integer> matchAncestorIds = new HashSet<>();
        final Set<Integer> withAncestors = new HashSet<>();
        for (final int id : List.copyOf(visibleIds)) {
            final AtlasRegionIndex.RegionMetadata metadata = index.metadata(id);
            metadata.parentPath().forEach(parent -> {
                withAncestors.add(parent.id());
                if (!request.query().isEmpty()) {
                    matchAncestorIds.add(parent.id());
                }
            });
        }
        withAncestors.addAll(visibleIds);
        final DefaultMutableTreeNode root = new DefaultMutableTreeNode(ROOT_LABEL);
        final Map<Integer, DefaultMutableTreeNode> nodes = new HashMap<>();
        for (final AtlasRegion region : index.regions()) {
            if (withAncestors.contains(region.id())) {
                nodes.put(region.id(), new DefaultMutableTreeNode(region));
            }
        }
        for (final AtlasRegion region : index.regions()) {
            final DefaultMutableTreeNode node = nodes.get(region.id());
            if (node == null) {
                continue;
            }
            final DefaultMutableTreeNode parent = region.parentId() == null
                    ? null : nodes.get(region.parentId());
            if (parent == null) {
                root.add(node);
            } else {
                parent.add(node);
            }
        }
        final String hintText = hintText(
                request, index, matched.size(), withAncestors.size());
        return new BrowserView(new DefaultTreeModel(root), Map.copyOf(nodes),
                suggestions, Set.copyOf(matchAncestorIds),
                request.planePresentRegionIds() == null
                        ? null : Set.copyOf(presentAndAncestors),
                hintText);
    }

    private void applyView(
            final BrowserRequest request,
            final BrowserView view) {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(() -> applyView(request, view));
            return;
        }
        if (request.generation() != viewGeneration) {
            return;
        }
        applyingView = true;
        try {
            tree.setModel(view.treeModel());
            displayedNodes = view.nodesById();
            planePresentAndAncestors = view.planePresentAndAncestors();
            final DefaultListModel<AtlasRegion> listModel =
                    (DefaultListModel<AtlasRegion>) suggestions.getModel();
            listModel.clear();
            view.suggestions().forEach(listModel::addElement);
            if (request.query().isEmpty()) {
                suggestionScroll.setVisible(false);
            } else {
                suggestionScroll.setVisible(true);
            }
            results.setVisible(!request.query().isEmpty() || browse.isSelected());
            results.setEnabled(isEnabled());
            tree.setEnabled(isEnabled());
            suggestionScroll.setEnabled(isEnabled());
            suggestions.setEnabled(isEnabled());
            final Set<Integer> expandIds = new HashSet<>(expandedRegionIds);
            if (!request.query().isEmpty()) {
                for (final int id : view.matchAncestorIds()) {
                    if (!request.collapsedWhileSearching().contains(id)) {
                        expandIds.add(id);
                    }
                }
            }
            expandIds.stream()
                    .filter(displayedNodes::containsKey)
                    .sorted(Comparator.comparingInt(
                            id -> regionIndex.metadata(id).parentPath().size()))
                    .map(this::treePathForId)
                    .filter(Objects::nonNull)
                    .forEach(tree::expandPath);
            hint.setText(view.hintText());
            if (highlightedRegionId != null
                    && !displayedNodes.containsKey(highlightedRegionId)
                    && request.query().isEmpty()
                    && !matchesScope(highlightedRegionId, request)) {
                // Keep the external selection visible in the status line while
                // a deliberate favourites/recent filter is active.
                tree.clearSelection();
            }
        } finally {
            applyingView = false;
        }
        synchronizeSelectionToViews();
        updateSelectionStatus();
        updateFavoriteButton();
        revalidate();
        repaint();
    }

    private Set<Integer> presentAndAncestors(
            final AtlasRegionIndex index,
            final Set<Integer> presentIds) {
        if (presentIds == null) {
            return Set.of();
        }
        final Set<Integer> present = new HashSet<>();
        for (final int id : presentIds) {
            try {
                final AtlasRegionIndex.RegionMetadata metadata =
                        index.metadata(id);
                present.add(id);
                metadata.parentPath().forEach(parent -> present.add(parent.id()));
            } catch (final IllegalArgumentException ignored) {
                // Ignore annotations absent from the verified ontology.
            }
        }
        return present;
    }

    private boolean matchesScope(
            final int id,
            final BrowserRequest request) {
        return switch (request.scope()) {
            case ALL -> true;
            case FAVORITES -> request.favoriteRegionIds().contains(id);
            case RECENT -> request.recentRegionIds().contains(id);
        };
    }

    private boolean matchesPresence(
            final int id,
            final BrowserRequest request,
            final Set<Integer> presentAndAncestors) {
        return !request.presentOnly()
                || request.planePresentRegionIds() == null
                || presentAndAncestors.contains(id);
    }

    private String hintText(
            final BrowserRequest request,
            final AtlasRegionIndex index,
            final int matchCount,
            final int visibleCount) {
        if (!request.query().isEmpty()) {
            if (matchCount == 0) {
                return "No matches — clear filters to search every Allen region";
            }
            return matchCount + " ranked matches — choose a suggestion or hierarchy row";
        }
        if (request.presentOnly()
                && request.planePresentRegionIds() != null
                && visibleCount == 0) {
            return "No regions are present on this slice";
        }
        return switch (request.scope()) {
            case ALL -> index.regions().size()
                    + " verified Allen regions — search or browse the hierarchy";
            case FAVORITES -> visibleCount == 0
                    ? "No favourites yet — select a structure and choose Favourite"
                    : visibleCount + " regions in favourite hierarchies";
            case RECENT -> visibleCount == 0
                    ? "No recent structures yet — activate a guide to add it here"
                    : visibleCount + " regions in recent hierarchies";
        };
    }

    private void installKeyboardActions() {
        query.getInputMap(JComponent.WHEN_FOCUSED).put(
                KeyStroke.getKeyStroke(KeyEvent.VK_DOWN, 0), "showSuggestions");
        query.getActionMap().put("showSuggestions", new AbstractAction() {
            @Override public void actionPerformed(final java.awt.event.ActionEvent event) {
                if (suggestions.getModel().getSize() > 0) {
                    suggestions.setSelectedIndex(0);
                    suggestions.requestFocusInWindow();
                }
            }
        });
        query.getInputMap(JComponent.WHEN_FOCUSED).put(
                KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "activateSuggestion");
        query.getActionMap().put("activateSuggestion", new AbstractAction() {
            @Override public void actionPerformed(final java.awt.event.ActionEvent event) {
                final AtlasRegion selected = suggestions.getSelectedValue();
                activate(selected == null && suggestions.getModel().getSize() > 0
                        ? suggestions.getModel().getElementAt(0) : selected);
            }
        });
        suggestions.getInputMap(JComponent.WHEN_FOCUSED).put(
                KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "activateSuggestion");
        suggestions.getActionMap().put("activateSuggestion", new AbstractAction() {
            @Override public void actionPerformed(final java.awt.event.ActionEvent event) {
                activate(suggestions.getSelectedValue());
            }
        });
        suggestions.getInputMap(JComponent.WHEN_FOCUSED).put(
                KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "returnToSearch");
        suggestions.getActionMap().put("returnToSearch", new AbstractAction() {
            @Override public void actionPerformed(final java.awt.event.ActionEvent event) {
                query.requestFocusInWindow();
            }
        });
        tree.getInputMap(JComponent.WHEN_FOCUSED).put(
                KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "activateTreeSelection");
        tree.getActionMap().put("activateTreeSelection", new AbstractAction() {
            @Override public void actionPerformed(final java.awt.event.ActionEvent event) {
                activatePath(tree.getSelectionPath());
            }
        });
        suggestions.addKeyListener(new KeyAdapter() {
            @Override public void keyPressed(final KeyEvent event) {
                if (event.getKeyCode() == KeyEvent.VK_UP
                        && suggestions.getSelectedIndex() == 0) {
                    query.requestFocusInWindow();
                    query.setCaretPosition(query.getDocument().getLength());
                }
            }
        });
    }

    private void activatePath(final TreePath path) {
        if (path == null) {
            return;
        }
        final Object last = path.getLastPathComponent();
        if (last instanceof DefaultMutableTreeNode node
                && node.getUserObject() instanceof AtlasRegion region) {
            activate(region);
        }
    }

    private void activate(final AtlasRegion region) {
        if (region == null || !isEnabled()) {
            return;
        }
        selectedRegionId = region.id();
        highlightedRegionId = region.id();
        final List<Integer> before = List.copyOf(recentRegionIds);
        recentRegionIds.remove(Integer.valueOf(region.id()));
        recentRegionIds.add(0, region.id());
        if (recentRegionIds.size() > MAX_RECENTS) {
            recentRegionIds.subList(MAX_RECENTS, recentRegionIds.size()).clear();
        }
        if (!before.equals(recentRegionIds)) {
            preferenceChangeListener.run();
        }
        updateSelectionStatus();
        updateFavoriteButton();
        activate.accept(region.acronym());
        if (scope.getSelectedItem() == RegionScope.RECENT) {
            rebuildCurrentView();
        }
    }

    private void setHighlightedRegion(
            final int id,
            final boolean fromSuggestions) {
        highlightedRegionId = id;
        synchronizingSelection = true;
        try {
            final TreePath path = treePathForId(id);
            if (path != null) {
                tree.setSelectionPath(path);
                tree.scrollPathToVisible(path);
            }
            if (!fromSuggestions) {
                for (int index = 0; index < suggestions.getModel().getSize(); index++) {
                    if (suggestions.getModel().getElementAt(index).id() == id) {
                        suggestions.setSelectedIndex(index);
                        suggestions.ensureIndexIsVisible(index);
                        break;
                    }
                }
            }
        } finally {
            synchronizingSelection = false;
        }
        updateSelectionStatus();
        updateFavoriteButton();
    }

    private void synchronizeSelectionToViews() {
        final Integer id = selectedRegionId;
        synchronizingSelection = true;
        try {
            if (id == null) {
                tree.clearSelection();
                suggestions.clearSelection();
            } else {
                final TreePath path = treePathForId(id);
                if (path != null) {
                    tree.setSelectionPath(path);
                    tree.scrollPathToVisible(path);
                } else {
                    tree.clearSelection();
                }
                boolean found = false;
                for (int index = 0; index < suggestions.getModel().getSize(); index++) {
                    if (suggestions.getModel().getElementAt(index).id() == id) {
                        suggestions.setSelectedIndex(index);
                        found = true;
                        break;
                    }
                }
                if (!found) {
                    suggestions.clearSelection();
                }
            }
        } finally {
            synchronizingSelection = false;
        }
    }

    private TreePath treePathForId(final int id) {
        final DefaultMutableTreeNode target = displayedNodes.get(id);
        if (target == null) {
            return null;
        }
        final List<Object> path = new ArrayList<>();
        for (DefaultMutableTreeNode node = target; node != null;
                node = (DefaultMutableTreeNode) node.getParent()) {
            path.add(0, node);
        }
        return new TreePath(path.toArray());
    }

    private void updateExpansion(final TreePath path, final boolean expanded) {
        if (applyingView || path == null) {
            return;
        }
        final Object last = path.getLastPathComponent();
        if (last instanceof DefaultMutableTreeNode node
                && node.getUserObject() instanceof AtlasRegion region) {
            if (expanded) {
                expandedRegionIds.add(region.id());
                collapsedWhileSearching.remove(region.id());
            } else {
                expandedRegionIds.remove(region.id());
                if (queryActive) {
                    collapsedWhileSearching.add(region.id());
                }
            }
        }
    }

    private void toggleFavorite() {
        final Integer id = activeRegionId();
        if (id == null) {
            return;
        }
        if (!favoriteRegionIds.add(id)) {
            favoriteRegionIds.remove(id);
        }
        preferenceChangeListener.run();
        updateFavoriteButton();
        if (scope.getSelectedItem() == RegionScope.FAVORITES) {
            rebuildCurrentView();
        }
    }

    private Integer activeRegionId() {
        return highlightedRegionId != null
                ? highlightedRegionId : selectedRegionId;
    }

    private void updateFavoriteButton() {
        final Integer id = activeRegionId();
        final boolean isFavorite = id != null && favoriteRegionIds.contains(id);
        favorite.setText(isFavorite ? "★ Favourite" : "☆ Favourite");
        favorite.setEnabled(isEnabled() && id != null);
    }

    private void updateSelectionStatus() {
        if (selectedRegionId == null || regionIndex == null) {
            selectionStatus.setText(" ");
            return;
        }
        final AtlasRegion region;
        try {
            region = regionIndex.region(selectedRegionId);
        } catch (final IllegalArgumentException ignored) {
            selectionStatus.setText("Selected region is not in the verified hierarchy");
            return;
        }
        final String path = regionIndex.metadata(region.id()).parentPathDisplay();
        final String presentLabel = planePresentRegionIds == null
                ? ""
                : planePresentAndAncestors == null
                        ? " — slice presence updating"
                        : planePresentAndAncestors.contains(region.id())
                                ? " — present on this slice"
                                : " — not on this slice";
        selectionStatus.setText(region.acronym() + " — " + region.name()
                + "  |  Parent: " + path + presentLabel);
        selectionStatus.setToolTipText(selectionStatus.getText());
    }

    private boolean containsRegion(final int id) {
        if (regionIndex != null) {
            try {
                regionIndex.region(id);
                return true;
            } catch (final IllegalArgumentException ignored) {
                return false;
            }
        }
        return regions.stream().anyMatch(region -> region.id() == id);
    }

    private static Set<Integer> validatedIds(
            final Set<Integer> ids,
            final String field) {
        Objects.requireNonNull(ids, field);
        if (ids.stream().anyMatch(id -> id == null || id <= 0)) {
            throw new IllegalArgumentException(
                    field + " must contain only positive region IDs");
        }
        return Set.copyOf(ids);
    }

    private String regionTooltip(final AtlasRegion region) {
        if (regionIndex == null) {
            return region.acronym() + " — " + region.name();
        }
        final String presence = planePresentRegionIds == null
                ? ""
                : planePresentAndAncestors == null
                        ? "<br>Slice presence updating"
                        : planePresentAndAncestors.contains(region.id())
                                ? "<br>Present on this slice"
                                : "<br>Not on this slice";
        return "<html>" + escapeHtml(region.acronym()) + " — "
                + escapeHtml(region.name()) + "<br>Parent path: "
                + escapeHtml(regionIndex.metadata(region.id())
                        .parentPathDisplay()) + presence + "</html>";
    }

    private static String escapeHtml(final String text) {
        return text.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;");
    }

    private static Color officialColor(final AtlasRegion region) {
        final String color = region.colorHexTriplet();
        if (color == null) {
            return null;
        }
        return new Color(Integer.parseInt(color, 16));
    }

    private final class RegionTreeRenderer
            extends DefaultTreeCellRenderer {
        @Override
        public Component getTreeCellRendererComponent(
                final JTree value,
                final Object node,
                final boolean selected,
                final boolean expanded,
                final boolean leaf,
                final int row,
                final boolean hasFocus) {
            super.getTreeCellRendererComponent(
                    value, node, selected, expanded, leaf, row, hasFocus);
            if (node instanceof DefaultMutableTreeNode treeNode
                    && treeNode.getUserObject() instanceof AtlasRegion region) {
                setText(region.acronym() + " — " + region.name());
                if (planePresentRegionIds != null
                        && planePresentAndAncestors != null
                        && !planePresentAndAncestors.contains(region.id())) {
                    setText(getText() + " — not on this slice");
                }
                setToolTipText(regionTooltip(region));
                setIcon(swatch(officialColor(region)));
            }
            return this;
        }
    }

    private final class RegionListRenderer extends DefaultListCellRenderer {
        @Override
        public Component getListCellRendererComponent(
                final JList<?> list,
                final Object value,
                final int index,
                final boolean selected,
                final boolean focus) {
            super.getListCellRendererComponent(
                    list, value, index, selected, focus);
            if (value instanceof AtlasRegion region) {
                final String absent = planePresentRegionIds != null
                        && planePresentAndAncestors != null
                        && !planePresentAndAncestors.contains(region.id())
                        ? " — not on this slice" : "";
                final String parentPath = regionIndex == null
                        ? ""
                        : "<br><small>Parent: " + escapeHtml(
                                regionIndex.metadata(region.id())
                                        .parentPathDisplay()) + "</small>";
                setText("<html><b>" + escapeHtml(region.acronym()) + "</b> — "
                        + escapeHtml(region.name()) + escapeHtml(absent)
                        + parentPath + "</html>");
                setIcon(swatch(officialColor(region)));
                setToolTipText(regionTooltip(region));
            }
            return this;
        }
    }

    private static javax.swing.Icon swatch(final Color color) {
        return color == null ? null : new javax.swing.Icon() {
            @Override public int getIconWidth() { return 12; }
            @Override public int getIconHeight() { return 12; }
            @Override public void paintIcon(
                    final Component component,
                    final Graphics graphics,
                    final int x,
                    final int y) {
                graphics.setColor(color);
                graphics.fillRect(x + 1, y + 1, 10, 10);
                graphics.setColor(Color.DARK_GRAY);
                graphics.drawRect(x + 1, y + 1, 10, 10);
            }
        };
    }

    private enum RegionScope {
        ALL("All regions"),
        FAVORITES("Favourites"),
        RECENT("Recent");

        private final String label;

        RegionScope(final String label) {
            this.label = label;
        }

        @Override public String toString() {
            return label;
        }
    }

    public record PreferenceSnapshot(
            Set<Integer> favoriteRegionIds,
            List<Integer> recentRegionIds) {
        public PreferenceSnapshot {
            favoriteRegionIds = validatedIds(
                    favoriteRegionIds, "favoriteRegionIds");
            recentRegionIds = List.copyOf(Objects.requireNonNull(
                    recentRegionIds, "recentRegionIds"));
            if (recentRegionIds.stream().anyMatch(id -> id == null || id <= 0)
                    || new HashSet<>(recentRegionIds).size()
                            != recentRegionIds.size()) {
                throw new IllegalArgumentException(
                        "recentRegionIds must contain unique positive IDs");
            }
        }

        public static PreferenceSnapshot empty() {
            return new PreferenceSnapshot(Set.of(), List.of());
        }
    }

    private record BrowserRequest(
            long generation,
            String query,
            RegionScope scope,
            Set<Integer> favoriteRegionIds,
            List<Integer> recentRegionIds,
            Set<Integer> planePresentRegionIds,
            boolean presentOnly,
            Set<Integer> collapsedWhileSearching) {
    }

    private record BrowserView(
            DefaultTreeModel treeModel,
            Map<Integer, DefaultMutableTreeNode> nodesById,
            List<AtlasRegion> suggestions,
            Set<Integer> matchAncestorIds,
            Set<Integer> planePresentAndAncestors,
            String hintText) {
    }
}
