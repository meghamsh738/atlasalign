# Third-party notices and scientific acknowledgements

Made by Meghamsh Teja Konda. AtlasAlign Lite code retains the existing MIT
license and AtlasAlign Lite contributor copyright notice in LICENSE.
This license does not relicense external tools, model weights or atlas data.

- **Fiji, ImageJ/ImageJ2 and SciJava:** supplied by the user's Fiji installation.
  Consult [ImageJ licensing](https://imagej.net/licensing/) and the notices in
  that distribution. Cite the tools used in the scientific workflow.
- **Bio-Formats:** supplied by Fiji, rather than redistributed in the plugin
  bundle. See [Bio-Formats](https://www.openmicroscopy.org/bio-formats/).
- **JHDF5 / HDF5:** supplied by Fiji, not redistributed in this add-on. The
  ilastik model preflight uses Fiji's JHDF5 19.04.1 reader and its bundled HDF5
  API to inspect workflow and export metadata read-only. Follow the notices
  distributed with the user's Fiji installation.
- **ilastik:** a separately installed local application; no executable, trained
  model or ilastik source code is redistributed. Prediction uses its documented
  headless interface. See [ilastik](https://www.ilastik.org/).
- **Jackson 2.18.0:** the binary bundle includes core, annotations and databind.
  These upstream JARs retain their embedded license/notice files. Jackson uses
  the Apache License 2.0; see [Jackson](https://github.com/FasterXML/jackson).
- **Allen Mouse Brain CCFv3 2017, 25 µm:** downloaded separately after terms
  acknowledgement. Source URLs, pinned lengths and SHA-256 values are in
  `atlasalign-atlas/src/main/resources/org/atlasalign/atlas/allen_mouse_25um.json`.
  Review [Allen terms](https://alleninstitute.org/legal/terms-of-use).
  Cite Wang Q et al. *The Allen Mouse Brain Common Coordinate Framework: A 3D
  Reference Atlas*. Cell. 2020;181(4):936–953.e20.
- **DeepSlice:** optional; neither runtime nor weights are redistributed.
  Consult [upstream source and terms](https://github.com/PolarBean/DeepSlice)
  for software, models and citation requirements.
- **ABBA adapter:** source remains isolated in `atlasalign-abba-adapter`; it is
  not included in the user plugin binary bundle. ABBA dependencies and notices
  remain governed by their upstream projects.

The synthetic demo macro is original project code under MIT. It contains no
laboratory data. Preserve upstream notices when redistributing binary bundles.


## S40 tutorial and interface illustrations

The S40 tissue in the repository front page, tutorial video and the plugin's `help/regions.png` and `help/trimming.png` illustrations comes from Bianca Ambrogina Silva, with Nicolas Chiaruttini / EPFL BioImaging & Optics, *Serial Coronal Sections Of An Adult Mouse Brain — Sample Dataset*, v1 (2021). AtlasAlign adds atlas outlines, interface elements, crops and instructional annotations. [Original dataset](https://zenodo.org/records/4715656) · [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)
