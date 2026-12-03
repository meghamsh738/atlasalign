# Validation notes

These results come from the December 2026 development calibration. They use specific images and acquisition settings. The separately packaged beta.3 has its own [release checks](RELEASE_NOTES.md#atlasalign-lite-010-beta3).

## Well established in the software checks

| Question | Test | Result |
| --- | --- | --- |
| Do exports keep the selected channel, time and pixel values? | A generated image encoded channel, depth, time and position in each pixel. The test reordered two channels and exported a region with a hole and a disconnected piece. | All 658,560 exported intensity values and 329,280 mask values matched their expected values. |
| Do regional measurements count objects inside the mask? | Four marked objects were placed in known positions in a calibrated stack. | Two centres fell inside. The measured region had 258,288 voxels and the expected volume. |
| Does the injury calculation use actual spacing? | Four generated sections had known areas, a preparation tear, a cavity and unequal section positions. | Both compartments agreed with the independent calculations. Removing one section marked the series partial. |

## Study-specific evidence

On the public S40 mouse section, we measured the fraction of border points within 1% of the retained tissue width, comparing distances in both directions and reporting the smaller fraction. The separated halves and tear were generated from the same image. They are variations of one specimen.

| S40 input | Before Border | After Border |
| --- | ---: | ---: |
| Intact section | 68% | 99% |
| Two displaced halves | 85% | 99% |
| Introduced tear | 50% | 85% |
| Isolated left half | 48% | 53% |
| Isolated right half | 28% | 20% |

The isolated halves use a narrower pixel tolerance than the intact section. The test excludes the synthetic cut between the displaced halves. A high outer-edge score can coexist with a misplaced midline or dentate gyrus. [Public specimen and walkthrough](S40_TUTORIAL.md)

In a separate five-slide navigation test, each of 106 marked section centres fell in its assigned crop. This tests whether a reviewer can reach each section. A centre label alone cannot establish that the entire tissue margin was included.

On two generated cell fields, the 2D and 3D detectors each found 20 clear cells and counted one intentionally ambiguous object. Body-mask overlap was lower in 3D than 2D. In one real fluorescence comparison, a revised detector found six of eleven clear labelled cells. These results support reviewing detections on an independent field before using counts.

## Still unresolved

- Partial bilateral tissue and torn or separated pieces can show a plausible outer rim with an incorrect midline, cut edge or internal landmark. Reviewer-guided placement remains important.
- A DeepSlice estimate depends on tissue, staining, runtime and cache. One S40 setup opened in 15.3 seconds, while a cold run took 65.1 seconds. Use the timing and anatomy from your setup. [Development DeepSlice guide](DEEPSLICE_PREVIEW.md)
- Numeric injury checks cover known geometry. Accuracy on injured tissue needs an independently traced serial series with known positions. Detector accuracy on a new stain or acquisition likewise needs separate labelled fields.

[Versioned test and release notes](RELEASE_NOTES.md) · [ROI measurement definitions](ANALYSIS.md)
