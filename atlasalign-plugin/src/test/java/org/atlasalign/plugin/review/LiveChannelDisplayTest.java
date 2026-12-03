package org.atlasalign.plugin.review;

import static org.junit.jupiter.api.Assertions.*;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import org.atlasalign.application.*;
import org.atlasalign.io.imagej.ImagePlusSourceImage;
import org.junit.jupiter.api.Test;

class LiveChannelDisplayTest {
    @Test void temporaryColorRendersBeforeCommitAndCancelRestoresWithoutScientificEdits() throws Exception {
        final byte[] pixels = new byte[100 * 80];
        java.util.Arrays.fill(pixels, (byte) 100);
        final var source = new ij.ImagePlus("live display", new ij.process.ByteProcessor(100, 80, pixels));
        final var before = new ImagePlusSourceImage(source).snapshot();
        final var basis = ReviewPluginFixtures.basis(before);
        final var controller = new ReviewController(new AlignmentReviewSession(basis),
                ReviewPluginFixtures.preview(), ReviewPluginFixtures::plane,
                () -> new ReviewAcceptanceVerification(before, basis.atlas()), Runnable::run, Runnable::run);
        final var canvas = new ReviewCanvas(controller);
        final var panel = new AtomicReference<ChannelDisplayPanel>();
        final var saved = controller.displaySettings();
        final var geometry = controller.state();
        try {
            SwingUtilities.invokeAndWait(() -> panel.set(new ChannelDisplayPanel(controller, canvas,
                    new ChannelPreviewRenderer(source, before.metadata(), 100, 80), ignored -> {})));
            final BufferedImage original = awaitFrame(canvas, null);
            final var temporary = new DisplaySettings(saved.mode(), saved.selectedChannel(), saved.slice(), saved.frame(),
                    List.of(new DisplaySettings.Channel(1, true, DisplaySettings.Lut.RED, 0, 100, false)));
            final var render = ChannelDisplayPanel.class.getDeclaredMethod("renderDisplay", DisplaySettings.class);
            render.setAccessible(true);
            SwingUtilities.invokeAndWait(() -> {
                try {
                    render.invoke(panel.get(), temporary);
                    assertSame(original, currentFrame(canvas), "Do not blank the image while rendering a slider change");
                } catch (ReflectiveOperationException error) { throw new AssertionError(error); }
            });
            assertEquals(0xff0000, awaitFrame(canvas, original).getRGB(0, 0) & 0xffffff);
            assertEquals(saved, controller.displaySettings(), "Live preview must not be persisted before OK");
            assertEquals(geometry, controller.state());
            final var preview = currentFrame(canvas);
            SwingUtilities.invokeAndWait(panel.get()::refresh);
            assertEquals(original.getRGB(0, 0), awaitFrame(canvas, preview).getRGB(0, 0));
            assertEquals(before, new ImagePlusSourceImage(source).snapshot());
        } finally {
            SwingUtilities.invokeAndWait(() -> { if (panel.get() != null) panel.get().close(); controller.close(); });
        }
    }

    private static BufferedImage currentFrame(final ReviewCanvas canvas) throws ReflectiveOperationException {
        final var field = ReviewCanvas.class.getDeclaredField("displayedChannelImage");
        field.setAccessible(true);
        return (BufferedImage) field.get(canvas);
    }
    private static BufferedImage awaitFrame(final ReviewCanvas canvas, final BufferedImage previous) throws Exception {
        final var result = new AtomicReference<BufferedImage>();
        for (int i = 0; i < 200; i++) {
            SwingUtilities.invokeAndWait(() -> {
                try { result.set(currentFrame(canvas)); }
                catch (ReflectiveOperationException error) { throw new AssertionError(error); }
            });
            if (result.get() != null && result.get() != previous) return result.get();
            Thread.sleep(10);
        }
        throw new AssertionError("No updated display frame");
    }
}
