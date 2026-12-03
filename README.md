# AtlasAlign Lite

Align mouse brain sections to the Allen Mouse Brain Atlas in Fiji/ImageJ2. Pick a brain region and export its raw image crop, mask and ROI outline. The development build also lets you train cell detectors, measure regions in 2D or 3D, and trace injury across a series.

**[Download the Fiji plugin · beta.3](https://github.com/meghamsh738/atlasalign/releases/download/v0.1.0-beta.3/atlasalign-lite-0.1.0-beta.3.zip)**　·　[Installation](docs/community/INSTALLATION.md)　·　[Quick start](docs/community/QUICKSTART.md)　·　[All guides](docs/community/README.md)

[![Watch the one-minute AtlasAlign tutorial. A mouse brain section in Fiji with Allen atlas boundaries and a dentate gyrus guide.](docs/community/media/s40-quickstart/atlasalign-quickstart-poster.png)](docs/community/S40_TUTORIAL.md)

*One minute with a real coronal section. Follow a dentate gyrus guide from atlas placement through ROI export. [Watch the walkthrough and see the image credits.](docs/community/S40_TUTORIAL.md)*

## Your first section

1. **Set up the atlas.** Install the plugin in a separate copy of Fiji with Java 17 or newer. Open **Plugins → AtlasAlign Lite → Atlas Setup** and select or download the Allen 25 µm atlas.
2. **Place the atlas.** Open your microscopy image and choose **Review Atlas Alignment**. Pick the structural channel and compare the atlas with landmarks you can see on the tissue.
3. **Export a region of interest (ROI).** Select a region, review the outline and choose your export channels. The crop retains the source intensities. A separate mask records which pixels belong to the region.

Try it with the [example image and captioned demo](docs/community/DEMO.md). You can save the project and reopen it for another review.

## Choose a workflow

**The beta.3 download** includes multichannel alignment review, saved projects, batch navigation and source-coordinate exports. **The development source on this branch** adds the workflows below. To try the newer controls, [build the development plugin](docs/community/DEVELOPMENT.md).

| What you have | What to do in AtlasAlign |
| --- | --- |
| A scan containing several sections | [Find and review sections](docs/community/GUIDED_WORKFLOWS.md). Edit or split a proposed crop, then open a section at a time. |
| A whole, partial or broken section | [Fit the atlas and preview its border](docs/community/PLACEMENT.md). Check each visible piece against an internal landmark. |
| One region you want to crop | [Place an atlas region manually](docs/community/PLACEMENT.md#place-one-region-manually). Move, rotate and edit its outline on the image. |
| A fluorescence field or confocal Z-stack | [Teach or load a cell detector](docs/community/CELLS.md). Review centres and cell bodies, then export counts and measurements. |
| Reviewed ROIs or an existing ilastik model | [Measure intensity, area or volume](docs/community/ANALYSIS.md), or [run ilastik object detection](docs/community/DETECTION_CCI.md#detect-and-review-objects). |
| An injured section or a serial injury study | [Trace surviving tissue and compare sections](docs/community/INJURY.md). Keep cavities and damaged edges separate. |
| Codex, Claude Code or your own OpenAI API key | [Connect AtlasAlign Assistant](assistant/README.md) to request a local border preview and open it in Fiji. |

## How well did the development build align S40?

In a development-build test on the public S40 section, border fitting increased the fraction of the intact outer edge within the test tolerance from **68% to 99%**. The isolated right half went from **28% to 20%** under its half-width tolerance. On partial tissue, check the cut edge and a visible landmark such as the dentate granule layer before using an atlas-derived ROI. [Read the measurements and their limits.](docs/community/VALIDATION.md)

## Project

Made by **Meghamsh Teja Konda**. The plugin code is MIT-licensed. Cite the software, atlas and optional tools you used. [Citation](CITATION.cff) · [License](LICENSE) · [Third-party notices](THIRD_PARTY_NOTICES.md) · [Contributing](CONTRIBUTING.md) · [Release history](docs/community/RELEASE_NOTES.md)
