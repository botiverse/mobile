# Raft mobile use tools

This package provides small, dependency-free Python libraries and CLIs for
repeatable Raft mobile device automation from a host machine.

The platform entrypoints are intentionally separate:

- `android-use` is Android/ADB only.
- `ios-use` is iOS/Xcode/simctl only.
- `ohos-use` is HarmonyOS hdc/Emulator only.

Only neutral lower-level helpers are shared (`device_use` command runner, SSH
remote execution, shell quoting, and result models). Platform command semantics
stay in the platform package so Android-specific behavior does not grow iOS flags
and vice versa.

`android-use` packages the older `scripts/slock_android_adb.py` workflow into a
library/CLI: ADB device discovery, install/launch/intent helpers, Kuikly
page open, diagnostics deep links, screenshots, uiautomator XML, input, and
logcat. The old script remains as a compatibility wrapper.

`ios-use` covers the repeatable Xcode/simulator operations that do not require
extra dependencies: simctl device discovery, boot/shutdown, xcodebuild build,
install/launch/terminate, open URL, screenshot, log capture, log analysis, and
remote SSH wrappers.

`ohos-use` covers HarmonyOS hdc target discovery, system information, Emulator
image/instance lifecycle, JPEG screenshots, UI layout JSON, device-pixel input,
shell, and bounded hilog capture. It uses the tools bundled with DevEco Studio;
DevBridge is not required.

The package is intentionally not tied to a single checkout. Defaults match the
Raft apps and `/Applications/DevEco-Studio.app`, but every path and identifier
can be overridden by CLI flags or environment variables.

## Install

From this repository:

```bash
python3 -m pip install ./tools/mobile-use
```

For one-off use without installing:

```bash
PYTHONPATH=tools/mobile-use/src python3 -m android_use --help
```

## Common Commands

### Android

Inspect ADB setup:

```bash
android-use doctor --pretty
android-use devices --pretty
```

Install, launch, and stop:

```bash
android-use install compose/androidApp/build/outputs/apk/debug/androidApp-debug.apk --pretty
android-use launch --pretty
android-use stop --pretty
android-use run-app compose/androidApp/build/outputs/apk/debug/androidApp-debug.apk --pretty
```

Open Slock/KMP surfaces:

```bash
android-use open-page compose_thread --page-data '{"channelId":"..."}' --pretty
android-use open-diagnostics --auto-close-ms 15000 --pretty
android-use start-intent -a build.raft.app.diagnostics.OPEN -n build.raft.app/.core.diagnostics.DiagnosticsDeepLinkActivity --pretty
```

Capture state and input:

```bash
android-use state --out /tmp/android-use --pretty
android-use tap 540 1200
android-use swipe --direction up
android-use key BACK
```

Capture/analyze logs:

```bash
android-use logcat --duration 10 --filter-regex 'Slock|Kuikly|AndroidRuntime' --out /tmp/android-use --pretty
android-use analyze-log /tmp/android-use/state-logcat.txt --pretty
android-use analyze-log /tmp/android-use/state-logcat.txt --trim-last-start --trim-out /tmp/android-use/last-start-logcat.txt --pretty
```

`analyze-log` counts app launches from ActivityTaskManager/ActivityManager
logcat markers for the configured Android package. Pass `--trim-last-start` to
analyze only the final app-start window; pass `--trim-out` to write that
last-start window to a separate file.

Remote host helpers:

```bash
android-use remote-devices builder-mac.local --pretty
android-use remote-run builder-mac.local -- adb devices
```

### iOS

Inspect Xcode/simctl setup:

```bash
ios-use doctor --pretty
ios-use devices --pretty
```

Build, install, launch, and stop:

```bash
ios-use build --workspace compose/iosApp/iosApp.xcworkspace --scheme iosApp --pretty
ios-use install --pretty
ios-use launch --pretty
ios-use terminate --pretty
ios-use run-app --workspace compose/iosApp/iosApp.xcworkspace --scheme iosApp --pretty
```

Simulator operations:

```bash
ios-use boot --device <simulator-udid> --pretty
ios-use shutdown --device <simulator-udid> --pretty
ios-use open-url buildraft://diagnostics --pretty
ios-use screenshot --out /tmp/ios-use --pretty
```

Drive UI interactions through `agent-device` by default (no XCTest loop, no
workspace required). Product-log verdicts stay in the caller:

```bash
ios-use doctor --pretty
ios-use tap-text Home --pretty
ios-use tap 0.5 0.9 --pretty
ios-use swipe --direction up --pretty
ios-use interact --actions '[{"type":"tapText","text":"Tasks"},{"type":"tapText","text":"Home","waitAfter":1}]' --pretty
```

`agent-device` must be on `PATH` (or set `AGENT_DEVICE_BIN`). The old
`QaAcceptanceLoopTests` file protocol remains as `--driver qa-loop` and still
needs `--workspace`. `tap` uses normalized coordinates (`0.0` to `1.0`).
`interact` accepts `tapText`, `tap`, `swipe`, `text`, `key`, and `wait`. A
swipe may use `direction`, or `x/y/x2/y2` with `coordinateSpace` `normalized`
or `points`. iOS interactive-pop is a coordinate swipe, not
`gesture swipe left-edge`.

Capture/analyze logs:

```bash
ios-use log --duration 10 --predicate 'process == "iosApp"' --out /tmp/ios-use --pretty
ios-use analyze-log /tmp/ios-use/state-ios-log.txt --pretty
```

Remote host helpers:

```bash
ios-use remote-devices builder-mac.local --pretty
ios-use remote-run builder-mac.local -- xcrun simctl list devices
```

### HarmonyOS

Inspect hdc, Emulator images, and connected targets:

```bash
ohos-use doctor --pretty
ohos-use devices --pretty
ohos-use emulator-images --device-type Phone --pretty
ohos-use emulator-list --pretty
```

Create and control an isolated phone emulator:

```bash
ohos-use emulator-create --name 'Raft QA' --device-type Phone --os-version 'HarmonyOS 6.1.1(24)' --memory 2 --pretty
ohos-use emulator-start --name 'Raft QA' --memory 2 --pretty
ohos-use emulator-stop --name 'Raft QA' --pretty
```

Capture state, input, and bounded logs:

```bash
ohos-use sysinfo --pretty
ohos-use state --out /tmp/ohos-use --pretty
ohos-use tap 180 300 --pretty
ohos-use swipe 600 2400 600 800 --velocity 1200 --pretty
ohos-use key Home --pretty
ohos-use hilog --duration 10 --out /tmp/ohos-use --pretty
```

`emulator-start` stays in the foreground so the caller owns its lifecycle. A
`raft proc` job with a 4GB memory cap can stop the emulator even with a 2GB
guest; use a bounded runtime background task for same-turn QA and stop the
instance afterward, or ask the machine owner to adjust the cap. DevBridge is
not required. Coordinates are device pixels, and multiple Connected targets
require an explicit `--device`.

## Library Sketch

```python
from android_use import AndroidConfig, AndroidDevice
from ios_use import IosConfig, IosSimulator
from ohos_use import OhosConfig, OhosDevice

android = AndroidDevice(AndroidConfig.from_defaults())
print(android.devices())

ios = IosSimulator(IosConfig.from_defaults(workspace="compose/iosApp/iosApp.xcworkspace"))
print(ios.devices())

ohos = OhosDevice(OhosConfig.from_defaults())
print(ohos.devices())
```

## Design Notes

- Commands return JSON so agents can paste concise evidence in Raft threads.
- Platform commands are built from structured APIs instead of ad hoc shell
  snippets.
- No credentials, signing material, or device addresses are stored in the
  package.
- The package prefers explicit failures: no connected target, missing
  ADB/Xcode tools, missing APK/app bundles, and unsupported device commands
  are reported as actionable errors.
