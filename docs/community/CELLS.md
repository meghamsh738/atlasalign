# Train a detector and measure cells

In the development build, open a fluorescence image and choose **Plugins → AtlasAlign Lite → Analyse cells…**. To use ROIs from an aligned section, choose **Analyze this section…** in its review window, then open **Cells & markers**. Use the original-resolution image for measurements.

## Teach a detector

1. Choose **Train a detector**. Select the marker channel and the optional nuclear channel. Add representative fields from the same acquisition.
2. Choose **Find candidates in this field**. Label clear cell bodies **Cell**, mark false detections **Reject**, and choose **Unsure** for ambiguous objects. Click **Add missing cell** to teach examples the first pass missed.
3. Select **Fit and preview detector**, then inspect a fresh field. Look for missed cells, merged neighbours and bright debris. In a confocal stack, scroll through adjacent planes to judge whether a bright spot belongs to the same body.
4. Choose **Save detector as new version**. To pause earlier, choose **Save training examples…** and resume them later.

## Use or improve a saved detector

Choose **Use saved detector**, select a detector matching the marker, channel order and acquisition scale, then **Preview detector**. Correct centres and outlines. Where a cell is clear but its boundary is unreliable, **Skip unreliable body mask** keeps the count. Select measurement channels and choose **Analyse this image**. Use **Improve detector…** to make a revised version, or **Import…** and **Export…** to share a profile. An exported profile can include example crops.

| Output | How to read it |
| --- | --- |
| `marked-source.tif` and `object-labels.tif` | Check detections on the image and inspect the labelled bodies. |
| `cells.csv` | Inspect each centre, review status, measured body and selected-channel measurements. |
| `regions.csv` and regional masks | Each cell counts in a region when its centre lies inside. A body can extend beyond the region. |
| `manifest.json` | Recover the settings and identify the files from the run. |

A calibrated single plane gives area in µm². A calibrated raw stack with verified Z spacing supports volume in µm³. A projection gives 2D profiles. The included confocal Iba1 starter uses a specific 16-bit nuclear/marker channel pair and acquisition scale. For a new acquisition, compare predictions with a field you labelled independently.

For an existing ilastik classifier, follow the [separate ilastik workflow](DETECTION_CCI.md). For exact per-channel intensities in an ROI, use [regional measurements](ANALYSIS.md).
