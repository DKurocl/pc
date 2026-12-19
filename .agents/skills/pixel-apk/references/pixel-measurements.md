# Pixel recording references

These targets come from the owner's Pixel at 3 px/dp. They refer to specific states and interactions. For each new app, use a control from a screen with the same behaviour. A duration alone does not describe its trajectory.

## 1. Clock navigation

Measured in Clock on 5 December. The first reliable incoming pill after the label changed was 24.0 dp wide at +32.0 ms. At +40.1 ms it was 25.75 dp. The outgoing pill was still 53.0 dp wide at that time. At rest the pill is 56 x 32 dp. The older 12-point trace and the newer contour fit are separate transitions. Against the older trace the kit is within 1 dp at 11/12 points when aligned at motion start, and 4/12 when aligned at first visibility. The measured mid-growth outline is close to a horizontally compressed full pill. At the nearest rendered width, twelve scan lines give 0.116 dp RMS chord error after width normalization, versus 2.471 dp with circular intermediate corners. Use `FamilyNavBar` and report both alignments when changing its timing. [Pixel contour measurements](https://github.com/DKurocl/pixel-apk/blob/7289b9af38bed9c3d83f227eadc62a7673a0476a/docs/restyle/kit-motion/phone/clock-pill.txt)

## 2. Settings navigation

At full hold on a 448 dp wide page, the measured left-edge scale and centre shift are .8511 and +25.32 dp. The right edge gives .8509 and -0.10 dp. The physical page outline at full hold has a visible top corner radius of about 126 px. Dividing by the measured scale and density gives approximately 49.25 dp for the untransformed page in the separate replay fixture. The actual app obtains its window geometry from the device. The generated `PageHost` uses this geometry. [Hold measurements](https://github.com/DKurocl/pixel-apk/blob/7289b9af38bed9c3d83f227eadc62a7673a0476a/docs/restyle/kit-motion/phone/settings-holds.csv) · [Model and residuals](https://github.com/DKurocl/pixel-apk/blob/restyle/kit-motion/docs/restyle/kit-motion/PREDICTIVE_BACK.md)

For a Settings-style Back commit, prime the scale spring on the preceding display pulse and start the travel and fade on the next one. Derive the impulse from time-stamped gesture progress before the spring starts. An extra release sample from a surface already in flight biases both the scale and its derivative. On the measured 120 Hz Pixel the pulse interval was 8.33 ms. The generated PageHost passes all 123 registered B1/B2 layer samples, comparing both width and horizontal centre at a common time within 16 ms and 1 dp. [Frame table and reproduction](https://github.com/DKurocl/pixel-apk/blob/restyle/kit-motion/docs/restyle/kit-motion/PHONE_BACK_FRAMES.md)

During B1 the outgoing centre moved 6.10 dp in 84.1 ms after inferred release. Shell's computed opacity at +80 ms is .620 and reaches zero near +133 ms. On cancellation the measured 1% to 90% scale return took 117 to 125 ms. Finger-up and movement back to the edge cannot be timed separately in these recordings. For forward navigation, the old and new pages move in opposite directions. Their measured positional separation is 96 dp in seven openings. [Two-layer measurements and confidence](https://github.com/DKurocl/pixel-apk/blob/7289b9af38bed9c3d83f227eadc62a7673a0476a/docs/restyle/kit-motion/PHONE_CHECKS.md)

## 3. Launch, press and controls

| Interaction | Measured on the phone | What the measurement supports |
| --- | --- | --- |
| Clock opened from launcher | Splash icon contrast fell below 2% after 132.8 ms. First reliable title was displaced by 18.67 dp. | Time the icon and page content separately. Process death is unobserved. |
| Clock held tab | Ripple contrast fell from 98% to 2% in 349 ms. | Visible width is clipped by the tab. The free ripple radius cannot be recovered at the boundary. |
| Settings switch | Six toggles, 20 dp travel. A 5.7 px overshoot was absent, 0.12 px is below the method's resolution. | Check centre and endpoints across repeated toggles. This result covers the measured switch. |
| Clock editor | Opening moves the sheet handle and reveals two distinct corner outlines. | Timing of a single morphing rounded mask does not describe these frames. |
| Clock Undo snackbar | Text gain .535 at +66 ms and .903 at +149 ms. | Text contrast is a proxy while the panel beneath it also moves. |

[All 12 checks with frame times, residuals and alternative models](https://github.com/DKurocl/pixel-apk/blob/7289b9af38bed9c3d83f227eadc62a7673a0476a/docs/restyle/kit-motion/PHONE_CHECKS.md)
