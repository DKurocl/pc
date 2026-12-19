"""Compare tab selection to the Pixel Clock ink landmark (google-motion section 8)."""
PHONE_FRAME_MS = 1000 / 120
PILL_FROM_INK_MS = 26


def matches_clock(ink, icon_fill, pill):
    return (None not in (ink, icon_fill, pill)
            and abs(icon_fill - ink) <= PHONE_FRAME_MS
            and abs(pill - ink - PILL_FROM_INK_MS) <= PHONE_FRAME_MS)
