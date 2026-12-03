# How AtlasAlign handles an image

## From microscope pixels to an atlas overlay

The microscope image supplies the pixel values and calibration. AtlasAlign reads the chosen channel, depth and time into a separate preview for alignment. The Allen atlas supplies labelled regions. Translation, rotation, scaling and local border edits change where those labels appear on the section. The stored coordinate mapping lets AtlasAlign return to the microscope pixels for export.

The slide queue uses section markers to choose a crop. A drawn anatomical ROI has a different job: it defines which pixels inside that crop belong to the region. Saved projects retain the section and alignment choices. To resume, open the matching original source image.

## Which decisions are automatic?

| Operation | Suggested by the software | Reviewed by the researcher |
| --- | --- | --- |
| Slide intake | Section crops based on image content | Joined neighbours, detached pieces and faint edges |
| Atlas placement | Starting pose and, with a compatible DeepSlice runtime, a plane estimate | Visible anatomy, biological side, cutting angle and midline |
| Border | Local movements of the atlas edge with geometry checks | Tears, cut edges, missing tissue and the final applied fit |
| Detection | Candidate centres, bodies or marker-positive signal from the selected detector | False positives, missed cells, merged objects and the marker's identity |
| Injury | An editable tissue trace or a reflected reference | Which side is injured, what was cut during preparation, and whether a bilateral comparison is defensible |

## What survives export?

The raw crop is rectangular. The binary ROI mask records the included pixels and preserves holes or disconnected pieces. When requested, a separate masked image sets the pixels outside that mask to zero. See the [coordinate conventions](../TRANSFORM_CONVENTIONS.md) and [source integrity rules](../SCIENTIFIC_INVARIANTS.md).

Regional cell counts use centre positions. Cell-body measurements can extend across the ROI boundary. A centre can be retained when an unreliable body mask is skipped. Physical area needs verified XY calibration, and physical volume needs calibrated depth. For a serial injury volume the required distance is between sampled brain sections. [Measurement definitions](ANALYSIS.md) · [Injury guide](INJURY.md)

## Where validation is still needed

The published software checks cover pixel preservation, known geometries and selected examples. Independent labels on representative acquisitions are needed for cell-detection accuracy. Real injury volumes need an independently reviewed serial set with trustworthy spacing. Difficult half sections need comparison against internal landmarks. [Calibration results](VALIDATION.md)
