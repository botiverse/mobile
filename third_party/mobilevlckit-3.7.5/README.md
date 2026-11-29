# MobileVLCKit 3.7.5-raft.1 (trimmed iOS dynamic xcframework)

`third_party/` holds reproducible custom builds of third-party dependencies that Raft apps ship with.
This directory builds a size-trimmed dynamic `MobileVLCKit.xcframework` from upstream VideoLAN
`VLCKit 3.7.5` (`libvlc 3.0.x`), keeping only the containers, codecs, and protocols Raft's iOS
fallback video engine (`compose/iosApp/iosApp/RaftIosVlcEngine.m`) actually uses.

## This entry

| | |
|---|---|
| Upstream VLCKit | [videolan/VLCKit](https://code.videolan.org/videolan/VLCKit) tag `3.7.5` = `a213fd113c5c014556b40765966e77d439f0ddf9` |
| Upstream libvlc | [videolan/vlc](https://code.videolan.org/videolan/vlc) `3.0.x` commit `6de05adcbaf2e8b85fe86aad4169393098628119` (`TESTEDHASH=6de05adc`) |
| Published artifact | `build.raft.third-party:mobilevlckit:3.7.5-raft.1` (`mobilevlckit-3.7.5-raft.1.zip` + `.sha256` + `.pom`) on `https://maven.artifacts.botiverse.dev` |
| Slices | `ios-arm64` (iOS 15.0+) and `ios-arm64-simulator` (iOS 15.0+), dynamic Mach-O frameworks with sibling `.dSYM` |
| Patch script | `patch_vlckit.py` (exact-anchor patcher applied to `buildMobileVLCKit.sh` and `libvlc/vlc/contrib/src/ffmpeg/rules.mak`) |
| Verification | `verify_xcframework.sh` (slices, Mach-O type, exported ObjC classes, VLC plugin inventory, `RaftIosVlcEngine.m` compile check, size ceiling) |
| Workflow | `.github/workflows/mobilevlckit-trimmed.yml` (`workflow_dispatch` only; `publish` input default `false`, default-branch guarded) |
| License | LGPL-2.1-or-later (`COPYING.txt` bundled in the zip; dynamic framework linking preserved for LGPL relinking compliance) |

## Why

Official `MobileVLCKit 3.7.5` ships a **39.15 MB** device binary because it bundles ~450 FFmpeg
decoders/demuxers plus desktop/network/subtitle/casting libraries (`libass`, `freetype`, `harfbuzz`,
`fribidi`, `libplacebo`, `libxml2`, `libvpx`, `libsmb2`, `libdsm`, `live555`, `libupnp`, `libzvbi`,
`taglib`, `soxr`, `chromecast`, `adaptive`, `ebur128`, etc.).

On Raft iOS, MP4/MOV/M4V/HLS and standalone audio already play through native `AVPlayer`.
`RaftIosVlcEngine.m` ONLY handles HTTP/HTTPS playback for containers `AVPlayer` cannot demux:
**WebM, MKV, MPEG-TS, MPEG-PS, and FLV**.

Trimming `MobileVLCKit` to that exact scope keeps zero-rewrite playback parity (streaming, seek,
playback rate, mute, VideoToolbox hardware decode, VP8/VP9/AV1/Opus/Vorbis software decode) while
reclaiming ~25–30 MB of uncompressed framework binary (and keeping the iOS `.ipa` well under Apple's
200 MB cellular download threshold).

## Kept vs stripped scope

### Kept contribs (`contrib/bootstrap --disable-all` + allowlist)
- `ffmpeg` (`--disable-everything --enable-small` + allowlist below) + `zlib`
- `ebml` (`utfcpp`) + `matroska` (WebM & MKV demuxer)
- `dvbpsi` (MPEG-TS demuxer)
- `dav1d` (arm64 NEON AV1 software decoder)
- `ogg` + `opus` (VLC's `opus` plugin decodes `A_OPUS` tracks whose MKV headers are packed with `xiph_PackHeaders`)

### Kept FFmpeg components
- **Demuxers**: `matroska`, `flv`, `mpegts`, `mpegps`, `ogg`, `mov`
- **Decoders**: `h264`, `hevc`, `vp8`, `vp9`, `mpeg2video`, `mpeg4`, `flv`, `h263`, `vp6`, `vp6f`, `vp6a`, `mjpeg`, `aac`, `aac_latm`, `mp3`, `mp2`, `mp1`, `ac3`, `eac3`, `vorbis`, `flac`, `alac`, `pcm_s16le`, `pcm_s16be`, `pcm_s24le`, `pcm_s32le`, `pcm_f32le`, `pcm_u8`, `pcm_mulaw`, `pcm_alaw`
- **Parsers**: `h264`, `hevc`, `vp8`, `vp9`, `av1`, `mpegvideo`, `mpeg4video`, `aac`, `aac_latm`, `mpegaudio`, `opus`, `vorbis`, `flac`, `ac3`
- **Bitstream filters**: `vp9_superframe`, `h264_mp4toannexb`, `hevc_mp4toannexb`, `aac_adtstoasc`, `extract_extradata`, `av1_frame_split`, `av1_metadata`
- **Protocols**: `file`, `pipe` (HTTP/HTTPS are handled by VLC's native `http`/`https` + Apple `securetransport` modules)

### Kept Apple / VLC native modules
- `videotoolbox` (H.264/HEVC/MPEG-4 hardware decode), `vout_ios`, `audiounit_ios`, `securetransport`, `http`/`https`, `ps`, `ts`, `mkv`, `avcodec`, `avformat`, `swscale`, `dav1d`, `opus`, `scaletempo` (playback rate), packetizers and audio/chroma converters.

### Stripped subsystems
- All unused contribs & plugins: `libass`, `freetype`, `fribidi`, `harfbuzz`, `libxml2`, `libplacebo`, `zvbi`, `taglib`, `soxr`, `smb2`, `dsm`, `sftp`, `nfs`, `upnp`, `microdns`, `chromecast`, `live555`, `realrtsp`, `sout`, `vlm`, `lua`, `adaptive` (HLS/DASH), `libvpx`, `aom`, `vorbis` contrib (decoded via FFmpeg), `flac` contrib (decoded via FFmpeg), `theora`, `speex`, `kate`, `libarchive`, `mpg123`, `faad2`, `openjpeg`, `gsm`, `spatialaudio`, `ebur128`, `x86_64` simulator slice.

## How to rebuild or bump

1. Update `patch_vlckit.py` (or `UPSTREAM_TAG` / `UPSTREAM_VLCKIT_SHA` / `UPSTREAM_VLC_SHA` in `.github/workflows/mobilevlckit-trimmed.yml`) and bump `PATCHED_VERSION` (e.g. `3.7.5-raft.2`). Releases on `maven.artifacts.botiverse.dev` are immutable and will refuse overwrite.
2. Run `.github/workflows/mobilevlckit-trimmed.yml` via `workflow_dispatch` with `publish=false` on a branch to build and verify.
3. Merge to `main`, then run `.github/workflows/mobilevlckit-trimmed.yml` on `main` with `publish=true`.
4. Update `compose/iosApp/MobileVLCKit.podspec` with the new version, URL, and SHA-256, and re-run `pod install` + `ios` CI.

## Rollback

Switch `pod 'MobileVLCKit'` in `compose/iosApp/Podfile` back to the official trunk spec (`pod 'MobileVLCKit', '3.7.5'`) and re-run `pod install`.
