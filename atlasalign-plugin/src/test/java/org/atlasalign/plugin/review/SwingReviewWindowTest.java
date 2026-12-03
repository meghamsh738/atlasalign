package org.atlasalign.plugin.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.awt.Component;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.Action;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JRootPane;
import javax.swing.JSlider;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;

class SwingReviewWindowTest {

    @org.junit.jupiter.api.Test
    void dispatcherOwnsHistoryOnlyInsideReviewAndOutsideText() {
        final var source = new javax.swing.JButton();
        final var undo = new java.util.concurrent.atomic.AtomicInteger();
        final var redo = new java.util.concurrent.atomic.AtomicInteger();
        for (int modifier : new int[]{java.awt.event.KeyEvent.CTRL_DOWN_MASK, java.awt.event.KeyEvent.META_DOWN_MASK}) {
            var event = new java.awt.event.KeyEvent(source, java.awt.event.KeyEvent.KEY_PRESSED, 1, modifier, java.awt.event.KeyEvent.VK_Z, 'z');
            assertTrue(SwingReviewWindow.dispatchUndoRedo(event, true, source, () -> undo.incrementAndGet() > 0, () -> redo.incrementAndGet() > 0));
            event = new java.awt.event.KeyEvent(source, java.awt.event.KeyEvent.KEY_PRESSED, 1, modifier | java.awt.event.KeyEvent.SHIFT_DOWN_MASK, java.awt.event.KeyEvent.VK_Z, 'z');
            assertTrue(SwingReviewWindow.dispatchUndoRedo(event, true, source, () -> undo.incrementAndGet() > 0, () -> redo.incrementAndGet() > 0));
        }
        assertEquals(2, undo.get()); assertEquals(2, redo.get());
        var event = new java.awt.event.KeyEvent(source, java.awt.event.KeyEvent.KEY_PRESSED, 1, java.awt.event.KeyEvent.META_DOWN_MASK, java.awt.event.KeyEvent.VK_Z, 'z');
        assertFalse(SwingReviewWindow.dispatchUndoRedo(event, false, source, () -> {throw new AssertionError();}, () -> false));
        assertFalse(SwingReviewWindow.dispatchUndoRedo(event, true, new javax.swing.JTextField(), () -> {throw new AssertionError();}, () -> false));
    }

    @Test
    void escapeIsInstalledOnRootPaneAndRunsCancellation() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            final JRootPane rootPane = new JRootPane();
            final AtomicInteger cancellations = new AtomicInteger();
            SwingReviewWindow.installEscapeCancellation(
                    rootPane, cancellations::incrementAndGet);

            final Object actionKey = rootPane.getInputMap(
                    JComponent.WHEN_IN_FOCUSED_WINDOW).get(
                            KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0));
            assertNotNull(actionKey);
            final Action action = rootPane.getActionMap().get(actionKey);
            assertNotNull(action);
            action.actionPerformed(new ActionEvent(
                    rootPane, ActionEvent.ACTION_PERFORMED, "escape"));
            assertEquals(1, cancellations.get());
        });
    }

    @Test
    void undoRedoBindingsSupportCommandAndControlAndPreserveTextEditing()
            throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            final JRootPane rootPane = new JRootPane();
            final AtomicReference<Component> focus = new AtomicReference<>(
                    new JButton("review"));
            final AtomicInteger undos = new AtomicInteger();
            final AtomicInteger redos = new AtomicInteger();
            SwingReviewWindow.installUndoRedo(rootPane, focus::get,
                    () -> {
                        undos.incrementAndGet();
                        return true;
                    }, () -> {
                        redos.incrementAndGet();
                        return true;
                    });

            for (final int modifiers : new int[]{
                    KeyEvent.CTRL_DOWN_MASK, KeyEvent.META_DOWN_MASK}) {
                final Object key = rootPane.getInputMap(
                        JComponent.WHEN_IN_FOCUSED_WINDOW).get(
                        KeyStroke.getKeyStroke(KeyEvent.VK_Z, modifiers));
                assertNotNull(key);
                rootPane.getActionMap().get(key).actionPerformed(null);
            }
            for (final int modifiers : new int[]{
                    KeyEvent.CTRL_DOWN_MASK | KeyEvent.SHIFT_DOWN_MASK,
                    KeyEvent.META_DOWN_MASK | KeyEvent.SHIFT_DOWN_MASK}) {
                final Object key = rootPane.getInputMap(
                        JComponent.WHEN_IN_FOCUSED_WINDOW).get(
                        KeyStroke.getKeyStroke(KeyEvent.VK_Z, modifiers));
                assertNotNull(key);
                rootPane.getActionMap().get(key).actionPerformed(null);
            }
            assertEquals(2, undos.get());
            assertEquals(2, redos.get());

            focus.set(new JTextField());
            final Object undoKey = rootPane.getInputMap(
                    JComponent.WHEN_IN_FOCUSED_WINDOW).get(KeyStroke
                            .getKeyStroke(KeyEvent.VK_Z,
                                    KeyEvent.CTRL_DOWN_MASK));
            rootPane.getActionMap().get(undoKey).actionPerformed(null);
            assertEquals(2, undos.get(),
                    "Review Undo must not steal an editable text field's history");
        });
    }

    @Test
    void activeWindowDispatcherConsumesOnlyEscapePress() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            final JButton source = new JButton();
            final AtomicInteger cancellations = new AtomicInteger();
            final KeyEvent escapePressed = new KeyEvent(source,
                    KeyEvent.KEY_PRESSED, 1L, 0, KeyEvent.VK_ESCAPE,
                    KeyEvent.CHAR_UNDEFINED);
            final KeyEvent escapeReleased = new KeyEvent(source,
                    KeyEvent.KEY_RELEASED, 2L, 0, KeyEvent.VK_ESCAPE,
                    KeyEvent.CHAR_UNDEFINED);
            final KeyEvent enterPressed = new KeyEvent(source,
                    KeyEvent.KEY_PRESSED, 3L, 0, KeyEvent.VK_ENTER, '\n');
            final KeyEvent modifiedEscape = new KeyEvent(source,
                    KeyEvent.KEY_PRESSED, 4L, KeyEvent.SHIFT_DOWN_MASK,
                    KeyEvent.VK_ESCAPE, KeyEvent.CHAR_UNDEFINED);

            assertEquals(false, SwingReviewWindow.dispatchEscape(
                    escapePressed, false, () -> {
                        cancellations.incrementAndGet();
                        return true;
                    }));
            assertEquals(false, SwingReviewWindow.dispatchEscape(
                    escapeReleased, true, () -> {
                        cancellations.incrementAndGet();
                        return true;
                    }));
            assertEquals(false, SwingReviewWindow.dispatchEscape(
                    enterPressed, true, () -> {
                        cancellations.incrementAndGet();
                        return true;
                    }));
            assertEquals(false, SwingReviewWindow.dispatchEscape(
                    modifiedEscape, true, () -> {
                        cancellations.incrementAndGet();
                        return true;
                    }));
            assertEquals(false, SwingReviewWindow.dispatchEscape(
                    escapePressed, true, () -> false));
            assertEquals(true, SwingReviewWindow.dispatchEscape(
                    escapePressed, true, () -> {
                        cancellations.incrementAndGet();
                        return true;
                    }));
            assertEquals(1, cancellations.get());
        });
    }

    @Test
    void planeDispatcherWorksAfterToolbarFocusButPreservesEditors()
            throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            final JButton pan = new JButton("Pan");
            final AtomicInteger movement = new AtomicInteger();
            final KeyEvent left = new KeyEvent(pan,
                    KeyEvent.KEY_PRESSED, 1L, 0, KeyEvent.VK_PAGE_UP,
                    KeyEvent.CHAR_UNDEFINED);
            final KeyEvent right = new KeyEvent(pan,
                    KeyEvent.KEY_PRESSED, 2L, 0, KeyEvent.VK_PAGE_DOWN,
                    KeyEvent.CHAR_UNDEFINED);
            final KeyEvent modified = new KeyEvent(pan,
                    KeyEvent.KEY_PRESSED, 3L, KeyEvent.SHIFT_DOWN_MASK,
                    KeyEvent.VK_PAGE_DOWN, KeyEvent.CHAR_UNDEFINED);

            assertEquals(true, SwingReviewWindow.dispatchPlaneNavigation(
                    left, true, pan, movement::addAndGet));
            assertEquals(-1, movement.get());
            assertEquals(true, SwingReviewWindow.dispatchPlaneNavigation(
                    right, true, pan, movement::addAndGet));
            assertEquals(0, movement.get());
            assertEquals(false, SwingReviewWindow.dispatchPlaneNavigation(
                    modified, true, pan, movement::addAndGet));
            assertEquals(false, SwingReviewWindow.dispatchPlaneNavigation(
                    right, false, pan, movement::addAndGet));

            for (final JComponent editor : new JComponent[]{
                    new JTextField(), new JComboBox<>(), new JSlider()}) {
                assertEquals(false,
                        SwingReviewWindow.dispatchPlaneNavigation(
                                right, true, editor,
                                movement::addAndGet));
            }
            assertEquals(0, movement.get());
        });
    }

    @Test
    void rootPanePlaneBindingsWorkAfterPanAndPreserveEditors()
            throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            final JRootPane root = new JRootPane();
            final JButton pan = new JButton("Pan");
            final JTextField editor = new JTextField();
            final AtomicReference<Component> focus =
                    new AtomicReference<>(pan);
            final AtomicInteger movement = new AtomicInteger();
            SwingReviewWindow.installPlaneNavigation(
                    root, focus::get, movement::addAndGet);

            for (final int arrow : new int[]{KeyEvent.VK_LEFT, KeyEvent.VK_RIGHT, KeyEvent.VK_UP, KeyEvent.VK_DOWN}) {
                assertEquals(null, root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).get(KeyStroke.getKeyStroke(arrow, 0)));
            }
            final Object previous = root.getInputMap(
                    JComponent.WHEN_IN_FOCUSED_WINDOW).get(
                            KeyStroke.getKeyStroke(KeyEvent.VK_PAGE_UP, 0));
            final Object next = root.getInputMap(
                    JComponent.WHEN_IN_FOCUSED_WINDOW).get(
                            KeyStroke.getKeyStroke(KeyEvent.VK_PAGE_DOWN, 0));
            root.getActionMap().get(previous).actionPerformed(null);
            root.getActionMap().get(next).actionPerformed(null);
            assertEquals(0, movement.get());

            focus.set(editor);
            root.getActionMap().get(next).actionPerformed(null);
            assertEquals(0, movement.get());
            assertEquals(null, root.getInputMap(
                    JComponent.WHEN_IN_FOCUSED_WINDOW).get(
                            KeyStroke.getKeyStroke(
                                    KeyEvent.VK_PAGE_DOWN,
                                    KeyEvent.SHIFT_DOWN_MASK)));
        });
    }
}
