package org.atlasalign.plugin.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.ActionEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import javax.swing.Action;
import javax.swing.JComboBox;
import javax.swing.JList;
import javax.swing.JTree;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.TreePath;
import org.atlasalign.atlas.AtlasRegion;
import org.junit.jupiter.api.Test;

class AtlasGuideBrowserTest {

    private static final List<AtlasRegion> REGIONS = List.of(
            new AtlasRegion(1, "root", "Mouse brain", null, 3,
                    List.of(2), "FFFFFF"),
            new AtlasRegion(2, "HPF", "Hippocampal formation", 1, 3,
                    List.of(3, 5), "7C5A12"),
            new AtlasRegion(3, "DG", "Dentate gyrus", 2, 3,
                    List.of(4), "00AABB"),
            new AtlasRegion(4, "DG-sg",
                    "Dentate gyrus, granule cell layer", 3, 3,
                    List.of(), "FF0000"),
            new AtlasRegion(5, "CA1", "Field CA1", 2, 3,
                    List.of(), "00FF00"));

    @Test
    void typingShowsRankedSuggestionsWithoutActivatingUntilEnter() throws Exception {
        final AtlasGuideBrowser[] panel = new AtlasGuideBrowser[1];
        final List<String> activated = new ArrayList<>();
        SwingUtilities.invokeAndWait(() -> panel[0] = new AtlasGuideBrowser(
                REGIONS, activated::add, Runnable::run));
        await(() -> findNamed(panel[0], "atlasGuideHint", javax.swing.JLabel.class)
                .getText().contains("verified Allen regions"));

        final JTextField search = findNamed(
                panel[0], "atlasGuideLiveSearch", JTextField.class);
        final JList<?> suggestions = findNamed(
                panel[0], "atlasGuideSuggestions", JList.class);
        SwingUtilities.invokeAndWait(() -> search.setText("granule cell"));
        await(() -> suggestions.getModel().getSize() == 1);

        onEdt(() -> {
            assertEquals("DG-sg",
                    ((AtlasRegion) suggestions.getModel().getElementAt(0)).acronym());
            suggestions.setSelectedIndex(0);
            assertTrue(activated.isEmpty(),
                    "typing and moving through typeahead results only highlight anatomy");
        });

        onEdt(() -> {
            final Action enter = search.getActionMap().get("activateSuggestion");
            enter.actionPerformed(new ActionEvent(
                    search, ActionEvent.ACTION_PERFORMED, "activate"));
            assertEquals(List.of("DG-sg"), activated);
            assertEquals(List.of(4), panel[0].recentRegionIds());
        });
    }

    @Test
    void queryFilteringRestoresThePreviouslyExpandedHierarchy() throws Exception {
        final AtlasGuideBrowser[] panel = new AtlasGuideBrowser[1];
        final List<String> activated = new ArrayList<>();
        SwingUtilities.invokeAndWait(() -> panel[0] = new AtlasGuideBrowser(
                REGIONS, activated::add, Runnable::run));
        await(() -> findNamed(panel[0], "atlasGuideHint", javax.swing.JLabel.class)
                .getText().contains("verified Allen regions"));
        final JTree tree = findNamed(panel[0], "atlasGuideHierarchy", JTree.class);
        final JTextField search = findNamed(
                panel[0], "atlasGuideLiveSearch", JTextField.class);
        final TreePath hpf = onEdt(() -> findTreePath(tree, 2));
        assertNotNull(hpf);
        onEdt(() -> {
            tree.expandPath(findTreePath(tree, 1));
            tree.expandPath(hpf);
            assertTrue(tree.isExpanded(hpf));
            search.setText("granule cell");
        });
        final JList<?> suggestions = findNamed(
                panel[0], "atlasGuideSuggestions", JList.class);
        await(() -> suggestions.getModel().getSize() == 1
                && findTreePath(tree, 4) != null);
        onEdt(() -> search.setText(""));
        await(() -> findNamed(panel[0], "atlasGuideHint", javax.swing.JLabel.class)
                .getText().contains("verified Allen regions"));

        onEdt(() -> {
            final TreePath restoredHpf = findTreePath(tree, 2);
            assertNotNull(restoredHpf);
            assertTrue(tree.isExpanded(restoredHpf),
                    "search must retain the user's hierarchy expansion state");
            assertTrue(activated.isEmpty());
        });
    }

    @Test
    void favoritesPresentFilterAndProgrammaticSelectionStayInSync() throws Exception {
        final AtlasGuideBrowser[] panel = new AtlasGuideBrowser[1];
        final List<String> activated = new ArrayList<>();
        SwingUtilities.invokeAndWait(() -> {
            panel[0] = new AtlasGuideBrowser(
                    REGIONS, activated::add, Runnable::run);
            panel[0].restorePreferences(new AtlasGuideBrowser.PreferenceSnapshot(
                    Set.of(3), List.of(5)));
            panel[0].setPlanePresentRegionIds(Set.of(4));
        });
        final JComboBox<?> scope = findNamed(
                panel[0], "atlasGuideScope", JComboBox.class);
        final javax.swing.JCheckBox presentOnly = findNamed(
                panel[0], "atlasGuidePresentOnly", javax.swing.JCheckBox.class);
        final JTree tree = findNamed(panel[0], "atlasGuideHierarchy", JTree.class);
        final javax.swing.JLabel status = findNamed(
                panel[0], "atlasGuideSelectionStatus", javax.swing.JLabel.class);
        await(() -> findTreePath(tree, 5) != null);

        onEdt(() -> {
            scope.setSelectedIndex(1);
            presentOnly.doClick();
        });
        await(() -> findTreePath(tree, 4) != null && findTreePath(tree, 5) == null);
        onEdt(() -> {
            panel[0].setSelectedRegionId(5);
            assertTrue(status.getText().contains("not on this slice"),
                    "an off-plane programmatic selection should remain labelled");
            assertTrue(activated.isEmpty(),
                    "canvas inspection synchronization must not activate a guide");
        });

        onEdt(() -> {
            scope.setSelectedIndex(0);
            presentOnly.doClick();
        });
        await(() -> findTreePath(tree, 5) != null);
        onEdt(() -> {
            final TreePath path = findTreePath(tree, 5);
            assertNotNull(path,
                    "turning off the slice filter restores access to every region");
            assertEquals(5, ((AtlasRegion) ((DefaultMutableTreeNode)
                    path.getLastPathComponent()).getUserObject()).id());
            assertEquals(Set.of(3), panel[0].favoriteRegionIds());
            assertEquals(List.of(5), panel[0].recentRegionIds());
            assertTrue(activated.isEmpty());
        });
    }

    @Test
    void setSelectedRegionIdSyncsTreeWithoutEchoingActivation() throws Exception {
        final AtlasGuideBrowser[] panel = new AtlasGuideBrowser[1];
        final List<String> activated = new ArrayList<>();
        SwingUtilities.invokeAndWait(() -> panel[0] = new AtlasGuideBrowser(
                REGIONS, activated::add, Runnable::run));
        await(() -> findNamed(panel[0], "atlasGuideHint", javax.swing.JLabel.class)
                .getText().contains("verified Allen regions"));
        final JTree tree = findNamed(panel[0], "atlasGuideHierarchy", JTree.class);
        onEdt(() -> {
            panel[0].setSelectedRegionId(4);
            final Object item = ((DefaultMutableTreeNode)
                    tree.getSelectionPath().getLastPathComponent()).getUserObject();
            assertEquals(4, ((AtlasRegion) item).id());
            assertTrue(activated.isEmpty());
        });
    }

    @Test
    void preferenceListenerTracksUserChangesButNotRestorationOrSync() throws Exception {
        final AtlasGuideBrowser[] panel = new AtlasGuideBrowser[1];
        final AtomicInteger preferenceChanges = new AtomicInteger();
        SwingUtilities.invokeAndWait(() -> {
            panel[0] = new AtlasGuideBrowser(REGIONS, ignored -> { }, Runnable::run);
            panel[0].setPreferenceChangeListener(preferenceChanges::incrementAndGet);
            panel[0].restorePreferences(new AtlasGuideBrowser.PreferenceSnapshot(
                    Set.of(5), List.of()));
            panel[0].setSelectedRegionId(4);
            assertEquals(0, preferenceChanges.get());
            assertEquals(new AtlasGuideBrowser.PreferenceSnapshot(Set.of(), List.of()),
                    AtlasGuideBrowser.PreferenceSnapshot.empty());
        });
        await(() -> findNamed(panel[0], "atlasGuideHint", javax.swing.JLabel.class)
                .getText().contains("verified Allen regions"));
        final JTextField search = findNamed(
                panel[0], "atlasGuideLiveSearch", JTextField.class);
        SwingUtilities.invokeAndWait(() -> search.setText("CA1"));
        final JList<?> suggestions = findNamed(
                panel[0], "atlasGuideSuggestions", JList.class);
        await(() -> suggestions.getModel().getSize() == 1);

        onEdt(() -> {
            search.getActionMap().get("activateSuggestion").actionPerformed(
                    new ActionEvent(search, ActionEvent.ACTION_PERFORMED, "activate"));
            assertEquals(1, preferenceChanges.get(),
                    "explicit activation persists the recent-region order");
            findNamed(panel[0], "atlasGuideFavoriteSelected", javax.swing.JButton.class)
                    .doClick();
            assertEquals(2, preferenceChanges.get(),
                    "favourite changes persist immediately");
        });
    }

    private static TreePath findTreePath(final JTree tree, final int regionId) {
        final DefaultMutableTreeNode root = (DefaultMutableTreeNode)
                tree.getModel().getRoot();
        return findTreePath(root, regionId, new ArrayList<>());
    }

    private static TreePath findTreePath(
            final DefaultMutableTreeNode node,
            final int regionId,
            final List<Object> prefix) {
        prefix.add(node);
        if (node.getUserObject() instanceof AtlasRegion region
                && region.id() == regionId) {
            return new TreePath(prefix.toArray());
        }
        for (int child = 0; child < node.getChildCount(); child++) {
            final TreePath path = findTreePath(
                    (DefaultMutableTreeNode) node.getChildAt(child),
                    regionId, new ArrayList<>(prefix));
            if (path != null) {
                return path;
            }
        }
        return null;
    }

    private static void await(final BooleanSupplier condition) throws Exception {
        final long deadline = System.nanoTime() + 3_000_000_000L;
        do {
            final AtomicBoolean satisfied = new AtomicBoolean();
            SwingUtilities.invokeAndWait(() -> satisfied.set(condition.getAsBoolean()));
            if (satisfied.get()) {
                return;
            }
            Thread.sleep(10);
        } while (System.nanoTime() < deadline);
        assertTrue(false, "timed out waiting for the browser model to update");
    }

    private static void onEdt(final Runnable action) throws Exception {
        SwingUtilities.invokeAndWait(action);
    }

    private static <T> T onEdt(final java.util.concurrent.Callable<T> action)
            throws Exception {
        final Object[] result = new Object[1];
        SwingUtilities.invokeAndWait(() -> {
            try {
                result[0] = action.call();
            } catch (final Exception error) {
                throw new RuntimeException(error);
            }
        });
        @SuppressWarnings("unchecked")
        final T cast = (T) result[0];
        return cast;
    }

    private static <T> T findNamed(
            final Container root,
            final String name,
            final Class<T> type) {
        for (final Component component : root.getComponents()) {
            if (type.isInstance(component) && name.equals(component.getName())) {
                return type.cast(component);
            }
            if (component instanceof Container child) {
                final T found = findNamed(child, name, type);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }
}
