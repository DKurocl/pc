# Frame checks

Use the same detector for a Compose film and a phone recording. It uses numpy and Pillow. Video also needs ffprobe and ffmpeg on PATH.

```sh
python scripts/flicker_scan.py film sample/family/build/reports/film --json scan.json
python scripts/flicker_scan.py video recording.mp4 --from 1.0 --to 2.2 --crop 0,300,1344,1600 --kind move --settle-ms 750 --json scan.json
```

The window in the second example is a choice for illustration. Crop coordinates are source pixels. Use Quick Settings screen record on the Pixel at 120 Hz, one gesture and one screen per clip. Hold still before and after. Keep the original clip without trimming or re-encoding. Select the window with the CLI. Packet presentation times determine elapsed milliseconds. The decoder preserves frames and checks its count against the complete packet list. The output includes the first packet index, relative frame indices, elapsed time and step sizes. The video's first and last frames serve as its resting references. An independent reference is needed to establish whether those two rest positions themselves are correct.

## Decision rules

All thresholds in this section are detector choices validated by the controls in tests/test_flicker_scan.py. Distance is mean absolute RGB difference on a zero-to-one scale. Ink is the mean absolute RGB distance from page colour, proportional to visible opacity on a uniform background. Films specify their page colour. For video the detector estimates it from the left edge of the first frame. Choose a crop whose left edge represents the background. Film noise is 0.002, video noise 0.006.

| Rule | Flag when | Control |
| --- | --- | --- |
| R0 | No regional step exceeds four times noise, unless the specification marks the scene static. | Unchanged motion film fails, declared still passes. |
| R1 | First frame differs from the independent before image by more than noise. | Wrong initial frame. |
| R2 | Last frame differs from the after image by more than noise. | Final picture shifted by 8 px. |
| R3 | Both steps at an isolated frame exceed four times noise and the two neighbours differ by at most one quarter of the smaller step. | Mid-fade return to the start or a one-frame blank. |
| R4 | Ink falls below half the smaller resting ink value. | A page-colour blank. |
| R5 | After the specified settle time a frame still differs from after by more than noise. | Ten percent ghost after settle. |
| R6 | Normalized progress from before falls more than 0.05 below its high-water mark, or 0.15 for an overshooting spring. | A 20 percent reversal. |
| R7 | A cut lacks exactly one step reaching 90 percent of the resting distance, or includes a frame farther than four times noise from both ends. | Intermediate picture in a cut. |
| R8 | An explicitly stable tag moves more than 0.5 px from its initial bounds. | One frame with a 3 px displacement. |
| R9 | Between the first and last active steps, at least two quiet frames precede a step over four times noise outside a declared hold. | Frozen interval then restart, with separate declared-hold and slow-tail controls. |

In a recording an internal timestamp gap longer than two median frame durations is reported as a warning. A recording can skip packets.

For a small glyph flagged by R0, inspect its silhouette in the original full-density PNGs. For separated strokes compare the occupied column bands at rest with the top edge of each band over time. Report the changed pixel coordinate together with the raw R0 result.

A linear fade, monotonic pill growth, clean cut and overshooting spring serve as good controls. The CLI exits 0 for clean input, 1 for findings and 2 for invalid input. A report names the rule, frame, time and value. Inspect the neighbours in the exported film. Crossfades can reduce ink and independently moving digits can reduce pixel-distance progress even when a particular path is smooth. With identical endpoints R6 cannot infer direction. For the current kit, CI retains the raw report and separately checks the explicitly reviewed findings in docs/restyle/kit-motion/film-findings.json.

## Limits

Robolectric gives virtual frames, a static reference colour scheme and no physical display timing. A phone recording shows the visible portion of the system splash and predictive Back. It cannot measure haptics, touch latency or presented frames the recorder missed. Use a phone trace when diagnosing jank or a refresh-rate change. Widget transitions and launcher layers require the actual launcher.

## Matching phone and harness evidence

Record at the owner's 120 Hz setting, dark theme and native resolution. Keep the complete original including still frames at both ends. For a predictive Back comparison enable touch locations, hold at the end of the drag, and capture release and cancellation in separate takes. Read tab timing from the frame where text/icon ink changes. For a width comparison reset each curve's origin to its first visible pill. Report both origins along with density and crop. Screen-record packet gaps are warnings. For a later physical-device performance run use FrameTimeline or Macrobenchmark FrameTimingMetric to measure missed presentation deadlines.
