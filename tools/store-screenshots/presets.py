"""Authoritative App Store Connect & Google Play store screenshot presets and compliance rules."""
from __future__ import annotations

from dataclasses import dataclass
from typing import Dict, Tuple


@dataclass(frozen=True)
class StorePreset:
    id: str
    store: str  # "app_store" | "google_play"
    display_type: str  # ASC display type or Play image bucket
    label: str
    width: int
    height: int
    frame_style: str  # "iphone" | "ipad" | "duo_inner" | "duo_outer" | "android_phone" | "android_tablet" | "feature_graphic"
    max_shots: int
    max_bytes: int
    require_no_alpha: bool = True
    allowed_sizes: Tuple[Tuple[int, int], ...] = ()
    play_min_side: int = 0
    play_max_side: int = 0

    @property
    def effective_allowed_sizes(self) -> Tuple[Tuple[int, int], ...]:
        return self.allowed_sizes or ((self.width, self.height),)

    @property
    def orientation(self) -> str:
        return "landscape" if self.width >= self.height else "portrait"


# Store-enforced limits:
# - App Store Connect: exact dimensions per display type, 24-bit opaque RGB PNG/JPEG (no alpha), up to 10 shots/locale.
# - Google Play: PNG/JPEG, opaque RGB recommended, 320..3840 px, max aspect 2:1, <= 8 MB each, up to 8 shots/bucket;
#   Feature Graphic: exact 1024x500 PNG/JPEG, <= 15 MB (no alpha).
PRESETS: Dict[str, StorePreset] = {
    "ios-iphone-69": StorePreset(
        id="ios-iphone-69",
        store="app_store",
        display_type="APP_IPHONE_67",
        label='iPhone 6.9" (App Store)',
        width=1320,
        height=2868,
        frame_style="iphone",
        max_shots=10,
        max_bytes=20 * 1024 * 1024,
        allowed_sizes=((1320, 2868), (1290, 2796), (2868, 1320), (2796, 1290)),
    ),
    "ios-iphone-65": StorePreset(
        id="ios-iphone-65",
        store="app_store",
        display_type="APP_IPHONE_65",
        label='iPhone 6.5" (App Store)',
        width=1284,
        height=2778,
        frame_style="iphone",
        max_shots=10,
        max_bytes=20 * 1024 * 1024,
        allowed_sizes=((1284, 2778), (1242, 2688), (2778, 1284), (2688, 1242)),
    ),
    "ios-ipad-13": StorePreset(
        id="ios-ipad-13",
        store="app_store",
        display_type="APP_IPAD_PRO_3GEN_129",
        label='iPad 13" (App Store)',
        width=2064,
        height=2752,
        frame_style="ipad",
        max_shots=10,
        max_bytes=20 * 1024 * 1024,
        allowed_sizes=((2064, 2752), (2048, 2732), (2752, 2064), (2732, 2048)),
    ),
    "ios-duo-inner": StorePreset(
        id="ios-duo-inner",
        store="app_store",
        display_type="APP_IPHONE_DUO",
        label="iPhone Duo Inner Unfolded (App Store)",
        width=2853,
        height=2007,
        frame_style="duo_inner",
        max_shots=10,
        max_bytes=20 * 1024 * 1024,
        allowed_sizes=((2853, 2007), (1398, 2034)),
    ),
    "ios-duo-outer": StorePreset(
        id="ios-duo-outer",
        store="app_store",
        display_type="APP_IPHONE_DUO",
        label="iPhone Duo Outer Folded (App Store)",
        width=1398,
        height=2034,
        frame_style="duo_outer",
        max_shots=10,
        max_bytes=20 * 1024 * 1024,
        allowed_sizes=((1398, 2034), (2853, 2007)),
    ),
    "android-phone": StorePreset(
        id="android-phone",
        store="google_play",
        display_type="phoneScreenshots",
        label="Android Phone (Google Play)",
        width=1080,
        height=1920,
        frame_style="android_phone",
        max_shots=8,
        max_bytes=8 * 1024 * 1024,
        allowed_sizes=((1080, 1920), (1242, 2208), (1080, 2160)),
        play_min_side=320,
        play_max_side=3840,
    ),
    "android-tablet-10": StorePreset(
        id="android-tablet-10",
        store="google_play",
        display_type="tenInchScreenshots",
        label='Android 10" Tablet (Google Play)',
        width=1600,
        height=2560,
        frame_style="android_tablet",
        max_shots=8,
        max_bytes=8 * 1024 * 1024,
        allowed_sizes=((1600, 2560), (2064, 2752), (2560, 1600)),
        play_min_side=320,
        play_max_side=3840,
    ),
    "play-feature-graphic": StorePreset(
        id="play-feature-graphic",
        store="google_play",
        display_type="featureGraphic",
        label="Google Play Feature Graphic (1024x500)",
        width=1024,
        height=500,
        frame_style="feature_graphic",
        max_shots=1,
        max_bytes=15 * 1024 * 1024,
        allowed_sizes=((1024, 500),),
    ),
}


def get_preset(preset_id: str) -> StorePreset:
    key = preset_id.strip()
    if key not in PRESETS:
        known = ", ".join(sorted(PRESETS))
        raise ValueError(f"Unknown preset '{preset_id}'. Known presets: {known}")
    return PRESETS[key]
