# Build the development plugin

The [beta.3 download](INSTALLATION.md) is the packaged public release. Build this branch to evaluate the newer slide finder, border fitting, manual region placement, cell training, injury analysis and assistant connection.

## Build and install

1. Install a JDK (Java 17 or newer), Maven and Python 3.10 or newer. Open a terminal in the repository root.
2. Run the tests and package the Fiji add-on into a new output directory.

   ```sh
   python3 scripts/test.py
   python3 scripts/package_beta.py --output dist
   ```

   On Windows, use `python` for `python3`. If you use a custom Maven repository, set `MAVEN_REPOSITORY` for both commands. The first build downloads Java dependencies.
3. In a separate copy of Fiji, install the six matching AtlasAlign JARs and the required Jackson JARs from the generated bundle. Follow the [installation guide](INSTALLATION.md) for directory locations and dependency checks. Use the JARs from the same build throughout.
4. Restart that copy of Fiji and open **Plugins → AtlasAlign Lite → About AtlasAlign Lite**. Check the version, complete **Atlas Setup** and open your first section.

## Optional components

| Component | When you need it |
| --- | --- |
| [DeepSlice](DEEPSLICE_PREVIEW.md) | Suggest a starting atlas plane with a separately verified local runtime. |
| [ilastik](DETECTION_CCI.md) | Apply compatible local pixel and object models. |
| [Confocal Iba1 starter](CELLS.md) | Its independent Python runtime needs NumPy, SciPy and scikit-image. The Fiji detector-training workflow is also available for other acquisitions. |
| [AtlasAlign Assistant](../../assistant/README.md) | Connect a local MCP client such as Codex or Claude Code, or use your own OpenAI API key. Requires Python 3.11+ and the matching Java helper. |

## Source map

| Directory | Responsibility |
| --- | --- |
| [atlasalign-core](../../atlasalign-core) | Image geometry, coordinate types and transforms. |
| [atlasalign-application](../../atlasalign-application) | Section alignment, fit constraints and application workflows. |
| [atlasalign-atlas](../../atlasalign-atlas) | Verified Allen atlas assets and ontology. |
| [atlasalign-io](../../atlasalign-io) | Reading microscope images and working in source coordinates. |
| [atlasalign-plugin](../../atlasalign-plugin) | Fiji commands and interfaces for registration, ROIs, cell detection, measurements and injury analysis. |
| [atlasalign-deepslice-adapter](../../atlasalign-deepslice-adapter) | Interface to the separate DeepSlice worker. |
| [atlasalign-abba-adapter](../../atlasalign-abba-adapter) | Isolated ABBA availability checks. This module is separate from the six-JAR Fiji installation. |
| [assistant](../../assistant) | Optional local connector, client setup and direct API command. |

Read the [source integrity rules](../SCIENTIFIC_INVARIANTS.md) and [coordinate conventions](../TRANSFORM_CONVENTIONS.md) before changing image or export code.
