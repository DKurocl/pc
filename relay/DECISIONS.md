# PC Relay decisions

Library: com.google.zxing:core:3.5.4 | The relay shows its pairing QR code and Android has no QR encoder; zxing's QRCodeWriter draws it, and R8 keeps only the encoder.

The rest of the relay's decisions (why it lives outside apps/, minSdk 30, plain views, its wake lock) are in
[apps/pc/DECISIONS.md](../apps/pc/DECISIONS.md), next to PC's, because the two apps share one API.
