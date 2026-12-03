# DeepSlice in the development build

These instructions apply to the development source. [Find the released Fiji download and its guide.](INSTALLATION.md)

The manual workflow needs no Python, TensorFlow or DeepSlice installation.
Select DeepSlice once to try it on a new section. AtlasAlign keeps a private,
verified model copy (about 2 GB) in the selected work directory. Initial preparation can take
over a minute. New reviews start with the checkbox selected once a successful
prediction using these directories takes 30 seconds or less. You can uncheck it
for any review. A slow or failed prediction clears the automatic selection. If
the first run is slow, select DeepSlice on the next review to measure the prepared copy.
If the prepared model fails its integrity check, choose a new empty work folder
with the verified runtime, then enable DeepSlice once to prepare a fresh copy.

DeepSlice proposes a starting level and cutting angles from copied preview pixels.
Review the suggested plane and anatomy before adjusting the border.

Earlier development validation exercised a separately provisioned **macOS arm64**
runtime using DeepSlice 1.2.8, Python 3.11.15 and TensorFlow 2.21.0. That evidence
applies to that runtime only. Windows/Linux DeepSlice and arbitrary pip
installations have not been established as supported by this beta.
No model weights or Python environment are included in the release.

Use the runtime/work-directory controls to select an existing verified runtime.
Keep its manifest, worker and weights intact. A plain environment without the
required runtime manifest will be rejected. Failed or unavailable prediction is
reported; use the manual starting-plane workflow instead of assuming a proposal
was produced.

Source and separate terms: [DeepSlice](https://github.com/PolarBean/DeepSlice).
Report the exact runtime and platform when reporting prediction issues. Never
include model weights or private images in an issue attachment.
