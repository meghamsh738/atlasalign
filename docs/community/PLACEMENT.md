# Choose an atlas placement

Open your image in Fiji and choose **Plugins → AtlasAlign Lite → Review Atlas Alignment**. For several sections in one scan, start with **Batch / Whole-Slide Review**, check the proposed section crops and open the one you want. These instructions describe the development build.

| What is on the slide? | Where to start | What to check |
| --- | --- | --- |
| A continuous section with both hemispheres | **Full** | Compare the midline, both outer borders and one internal structure on each side. |
| One hemisphere | **Half** | Confirm the visible anatomical side when known. A straight cut edge can help identify the midline. |
| More than half, with a remnant across the midline | **Half** with a supported opposite-side remnant, or manual placement | Identify the midline first. If the rim looks plausible but the midline lands inside the preserved hemisphere, adjust placement before exporting. |
| Two separated hemispheres | **Disjoined** | Inspect the pose of each piece and both edges facing the gap. A tear within one hemisphere does not by itself make two atlas halves. |
| One identifiable region in incomplete tissue | **Place an atlas region manually** | Check the region directly against its local anatomy. |

If the tissue extends across the midline but the remnant suggestion misses it, use **Full** placement with manual landmark pairs to position the midline. Adjust the border only where tissue is visible. On one tested partial section this improved the midline, while portions of the outer rim still needed review.

## Fit the border

1. In **Outline & plane**, check the cyan tissue outline and the atlas position. An optional [DeepSlice suggestion](DEEPSLICE_PREVIEW.md) supplies a starting plane. Look for an internal landmark such as the dentate granule layer or corpus callosum.
2. Open **Border** to preview the fit. On full sections the plugin calculates the sides separately and applies the complete result together. Green shows the proposed fit, orange the applied atlas and cyan the tissue target.
3. For a tear or an edge outside the photographed tissue, select the affected dots and use **Ignore damaged edge**. Use **Preview warp**, inspect the overall fit and choose **Apply warp**. If the requested move would fold the atlas, the previous placement and editable dots are retained. The failure details identify the limiting side or location.
4. Use **Interior** if an internal landmark still needs adjustment. Save the project so you can reopen the same placement and ROI outlines.

## Place one region manually

Choose **Place an atlas region manually** in the single-section dialog. Pick the structure and side, move it onto the tissue, then rotate, resize or drag its outline points. **Export ROI crops…** saves the selected source channels and a mask. Use **Project** to save or reopen the placement.

[Detailed section review](REVIEW_GUIDE.md) · [Measured border performance](VALIDATION.md)
