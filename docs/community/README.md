# AtlasAlign guides

## Install the released plugin

| Task | Guide |
| --- | --- |
| Install beta.3, its dependencies and the Allen atlas | [Installation and troubleshooting](INSTALLATION.md) |
| Review the first section and export a region | [Quick start](QUICKSTART.md) |
| Try an image before bringing your own | [Mock immunofluorescence image and video](DEMO.md) |
| Configure the optional plane estimator | [DeepSlice setup for the beta](DEEPSLICE.md) |
| Check versions and tested platforms | [Release notes](RELEASE_NOTES.md) |

## Work with the development build

These guides cover the source in this branch. Start with [building and installing the development version](DEVELOPMENT.md).

| Task | Guide |
| --- | --- |
| Watch an atlas-guided ROI export | [Public S40 example, 60 seconds](S40_TUTORIAL.md) |
| Find sections on a slide, edit markers and check cutting tilt | [Guided workflows](GUIDED_WORKFLOWS.md) |
| Choose full, half, disjoined or manual regional placement | [Placement and borders](PLACEMENT.md) |
| Adjust alignment, edit ROIs, save and export | [Section review and ROI export](REVIEW_GUIDE.md) |
| Configure and time a DeepSlice starting-plane suggestion | [Development DeepSlice guide](DEEPSLICE_PREVIEW.md) |
| Teach or load a detector for 2D fields or confocal stacks | [Cells and measurements](CELLS.md) |
| Use two ilastik models or measure marker-positive area | [Object detection, review and serial summaries](DETECTION_CCI.md) |
| Measure native pixels, channel intensities, area and volume | [Regional measurements and output files](ANALYSIS.md) |
| Trace tissue after injury, including single-hemisphere input | [Controlled cortical impact (CCI) and serial sections](INJURY.md) |
| Request a preview from an AI client | [Assistant setup, commands and image sharing](../../assistant/README.md) |
| Understand how the workflows use source pixels and atlas geometry | [Design and method notes](DESIGN_NOTES.md) |
| Understand what has been tested | [Validation notes and known limits](VALIDATION.md) |

The technical references describe [source-image integrity](../SCIENTIFIC_INVARIANTS.md) and [coordinate conventions](../TRANSFORM_CONVENTIONS.md).
