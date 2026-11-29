#!/usr/bin/env python3
"""Patch upstream VideoLAN VLCKit 3.7.5 (and libvlc 6de05adc) for Raft's trimmed iOS build.

Raft only routes containers that AVPlayer cannot demux (WebM, MKV, MPEG-TS, MPEG-PS, FLV) over
HTTP/HTTPS into MobileVLCKit (compose/iosApp/iosApp/RaftIosVlcEngine.m). This script deterministically
trims contribs, FFmpeg components, VLC configure options, and unused VLC plugins, limits iOS slices
to arm64 device + arm64 simulator, raises the deployment floor to iOS 15.0, and disables code signing
during unsigned CI xcframework archiving.

Every patch uses exact string anchors and exits non-zero if upstream changes unexpectedly.
"""

from __future__ import annotations

import argparse
from pathlib import Path
import sys


def replace_once(text: str, old: str, new: str, label: str) -> str:
    count = text.count(old)
    if count != 1:
        raise RuntimeError(f"{label}: expected anchor exactly once, found {count}")
    return text.replace(old, new, 1)


def patch_build_script(path: Path) -> None:
    text = path.read_text(encoding="utf-8")

    # 1. Raise iOS deployment floor to 15.0 (matches compose/iosApp/Podfile and Xcode 26/27).
    text = replace_once(
        text,
        "SDK_MIN=9.0\n",
        "SDK_MIN=15.0\n",
        "buildMobileVLCKit.sh: SDK_MIN",
    )

    # 1b. Clear PKG_CONFIG_LIBDIR alongside PKG_CONFIG_PATH between platform builds.
    text = replace_once(
        text,
        '    export PKG_CONFIG_PATH=""\n',
        '    export PKG_CONFIG_PATH=""\n    unset PKG_CONFIG_LIBDIR\n',
        "buildMobileVLCKit.sh: unset PKG_CONFIG_LIBDIR in cleantheenvironment",
    )

    # 2. Build arm64-only simulator slice (no x86_64 Intel simulator bloat).
    text = replace_once(
        text,
        '''        if [ "$IOS" = "yes" ]; then
            if [ "$PLATFORM" = "iphonesimulator" ]; then
                architectures="arm64 x86_64"''',
        '''        if [ "$IOS" = "yes" ]; then
            if [ "$PLATFORM" = "iphonesimulator" ]; then
                architectures="arm64"''',
        "buildMobileVLCKit.sh: xcodebuild simulator archs",
    )

    # 3. Allow unsigned xcodebuild archive on CI runners without signing certificates.
    text = replace_once(
        text,
        '''               ${bitcodeflag} \\
               SKIP_INSTALL=no \\
               > ${out}''',
        '''               ${bitcodeflag} \\
               SKIP_INSTALL=no \\
               CODE_SIGNING_ALLOWED=NO \\
               CODE_SIGNING_REQUIRED=NO \\
               CODE_SIGN_IDENTITY="" \\
               EXPANDED_CODE_SIGN_IDENTITY="" \\
               > ${out}''',
        "buildMobileVLCKit.sh: xcodebuild archive unsigned flags",
    )

    # 4. Optimize libvlc, VLC plugins, and contribs for size (-Os) in Release builds.
    text = replace_once(
        text,
        '''    EXTRA_CFLAGS+=" -arch ${ACTUAL_ARCH}"''',
        '''    if [ "$DEBUG" != "yes" ]; then
        EXTRA_CFLAGS+=" -Os"
    fi
    EXTRA_CFLAGS+=" -arch ${ACTUAL_ARCH}"''',
        "buildMobileVLCKit.sh: Release -Os optimization",
    )

    # 5. Trim contribs to an explicit allowlist via --disable-all + --enable-*.
    old_contrib_bootstrap = '''    ../bootstrap --build=${BUILD_TRIPLET} --host=${HOST_TRIPLET} --prefix=${VLCROOT}/contrib/${OSSTYLE}${PLATFORM_IDENTIFIER}-${HOST_TRIPLET}-${ARCH} --disable-gpl \\
        --enable-ad-clauses \\
        --disable-gnuv3 \\
        --disable-disc \\
        --disable-sdl \\
        --disable-SDL_image \\
        --disable-iconv \\
        --enable-zvbi \\
        --disable-kate \\
        --disable-caca \\
        --disable-gettext \\
        --disable-mpcdec \\
        --enable-upnp \\
        --disable-gme \\
        --disable-srt \\
        --disable-tremor \\
        --enable-vorbis \\
        --disable-sidplay2 \\
        --disable-samplerate \\
        --disable-goom \\
        --disable-vncserver \\
        --disable-orc \\
        --disable-schroedinger \\
        --disable-libmpeg2 \\
        --disable-chromaprint \\
        --disable-mad \\
        --enable-fribidi \\
        --enable-libxml2 \\
        --enable-freetype2 \\
        --enable-ass \\
        --disable-fontconfig \\
        --disable-gpg-error \\
        --disable-vncclient \\
        --disable-gnutls \\
        --disable-lua \\
        --disable-luac \\
        --disable-aribb24 \\
        --disable-aribb25 \\
        --enable-vpx \\
        --enable-libdsm \\
        --enable-smb2 \\
        --enable-libplacebo \\
        --disable-sparkle \\
        --disable-growl \\
        --disable-breakpad \\
        --disable-ncurses \\
        --disable-asdcplib \\
        --enable-soxr \\
        ${CUSTOMOSOPTIONS} \\
        ${BITCODEOPTION} \\
        --enable-taglib > ${out}

    rm -f config.mak
    echo "EXTRA_CFLAGS += ${EXTRA_CFLAGS}" >> config.mak
    echo "EXTRA_LDFLAGS += ${EXTRA_LDFLAGS}" >> config.mak
    make fetch -j$MAKE_JOBS'''

    new_contrib_bootstrap = '''    ../bootstrap --build=${BUILD_TRIPLET} --host=${HOST_TRIPLET} --prefix=${VLCROOT}/contrib/${OSSTYLE}${PLATFORM_IDENTIFIER}-${HOST_TRIPLET}-${ARCH} \\
        --disable-gpl \\
        --enable-ad-clauses \\
        --disable-gnuv3 \\
        --disable-disc \\
        --disable-net \\
        --disable-sout \\
        --enable-small \\
        --disable-all \\
        --enable-zlib \\
        --enable-ffmpeg \\
        --enable-utfcpp \\
        --enable-ebml \\
        --enable-matroska \\
        --enable-dvbpsi \\
        --enable-dav1d \\
        --enable-ogg \\
        --enable-opus \\
        ${CUSTOMOSOPTIONS} \\
        ${BITCODEOPTION} > ${out}

    rm -f config.mak
    echo "EXTRA_CFLAGS += ${EXTRA_CFLAGS}" >> config.mak
    echo "EXTRA_LDFLAGS += ${EXTRA_LDFLAGS}" >> config.mak
    make list
    make fetch -j$MAKE_JOBS'''

    text = replace_once(
        text,
        old_contrib_bootstrap,
        new_contrib_bootstrap,
        "buildMobileVLCKit.sh: contrib bootstrap allowlist",
    )

    # 6. Trim VLC configure flags to match the kept contrib + playback feature set.
    old_vlc_configure = '''    ${VLCROOT}/configure \\
        --prefix="${PREFIX}" \\
        --host="${HOST_TRIPLET}" \\
        --with-contrib="${VLCROOT}/contrib/${OSSTYLE}${PLATFORM_IDENTIFIER}-${HOST_TRIPLET}-${ARCH}" \\
        --enable-static \\
        ${DEBUGFLAG} \\
        ${SCARYFLAG} \\
        --disable-macosx \\
        --disable-macosx-avfoundation \\
        --disable-shared \\
        --enable-opus \\
        --disable-faad \\
        --disable-lua \\
        --disable-a52 \\
        --enable-fribidi \\
        --disable-qt --disable-skins2 \\
        --disable-vcd \\
        --disable-vlc \\
        --disable-vlm \\
        --disable-nls \\
        --disable-sse \\
        --disable-notify \\
        --enable-live555 \\
        --enable-realrtsp \\
        --enable-swscale \\
        --disable-projectm \\
        --enable-libass \\
        --enable-libxml2 \\
        --disable-goom \\
        --disable-dvdread \\
        --disable-dvdnav \\
        --disable-bluray \\
        --disable-linsys \\
        --disable-libva \\
        --disable-gme \\
        --disable-tremor \\
        --enable-vorbis \\
        --disable-fluidsynth \\
        --disable-jack \\
        --disable-pulse \\
        --disable-mtp \\
        --enable-ogg \\
        --enable-speex \\
        --enable-theora \\
        --enable-flac \\
        --disable-screen \\
        --enable-freetype \\
        --enable-taglib \\
        --enable-smb2 \\
        --disable-mmx \\
        --disable-sparkle \\
        --disable-addonmanagermodules \\
        --disable-mad > ${out}'''

    new_vlc_configure = '''    # Isolate pkg-config to the iOS contrib tree so host macOS Homebrew .pc files (gnutls, ncursesw, etc.) never leak in.
    export PKG_CONFIG_LIBDIR="${VLCROOT}/contrib/${OSSTYLE}${PLATFORM_IDENTIFIER}-${HOST_TRIPLET}-${ARCH}/lib/pkgconfig"
    ${VLCROOT}/configure \\
        --prefix="${PREFIX}" \\
        --host="${HOST_TRIPLET}" \\
        --with-contrib="${VLCROOT}/contrib/${OSSTYLE}${PLATFORM_IDENTIFIER}-${HOST_TRIPLET}-${ARCH}" \\
        --enable-static \\
        --disable-shared \\
        ${DEBUGFLAG} \\
        ${SCARYFLAG} \\
        --enable-avformat \\
        --enable-swscale \\
        --enable-matroska \\
        --enable-dav1d \\
        --enable-opus \\
        --disable-gnutls \\
        --disable-ncurses \\
        --disable-sout \\
        --disable-vlm \\
        --disable-lua \\
        --disable-vlc \\
        --disable-qt --disable-skins2 \\
        --disable-nls \\
        --disable-notify \\
        --disable-macosx \\
        --disable-macosx-avfoundation \\
        --disable-sparkle \\
        --disable-addonmanagermodules \\
        --disable-live555 \\
        --disable-realrtsp \\
        --disable-vcd \\
        --disable-dvdread \\
        --disable-dvdnav \\
        --disable-bluray \\
        --disable-linsys \\
        --disable-libva \\
        --disable-screen \\
        --disable-mtp \\
        --disable-jack \\
        --disable-pulse \\
        --disable-projectm \\
        --disable-goom \\
        --disable-smb2 \\
        --disable-sftp \\
        --disable-nfs \\
        --disable-upnp \\
        --disable-microdns \\
        --disable-chromecast \\
        --disable-archive \\
        --disable-srt \\
        --disable-librist \\
        --disable-libass \\
        --disable-freetype \\
        --disable-fribidi \\
        --disable-harfbuzz \\
        --disable-libxml2 \\
        --disable-taglib \\
        --disable-soxr \\
        --disable-zvbi \\
        --disable-libplacebo \\
        --disable-svg \\
        --disable-svgdec \\
        --disable-aribsub \\
        --disable-aribb25 \\
        --disable-ogg \\
        --disable-vorbis \\
        --disable-flac \\
        --disable-vpx \\
        --disable-aom \\
        --disable-speex \\
        --disable-theora \\
        --disable-kate \\
        --disable-mod \\
        --disable-mpc \\
        --disable-gme \\
        --disable-fluidsynth \\
        --disable-fluidlite \\
        --disable-tremor \\
        --disable-faad \\
        --disable-a52 \\
        --disable-dca \\
        --disable-mad \\
        --disable-mpg123 \\
        --disable-postproc \\
        --disable-libmpeg2 \\
        --disable-png \\
        --disable-jpeg \\
        --disable-spatialaudio \\
        --disable-ebur128 \\
        --disable-mmx \\
        --disable-sse > ${out}'''

    text = replace_once(
        text,
        old_vlc_configure,
        new_vlc_configure,
        "buildMobileVLCKit.sh: VLC configure flags",
    )

    # 7. Blacklist heavy unused built-in VLC plugins (adaptive HLS/DASH engine, FTP/MMS/Bonjour,
    #    stream output / muxers, broadcast subtitle/teletext decoders).
    text = replace_once(
        text,
        '''    output_udp
    output_livehttp
    "''',
        '''    output_udp
    output_livehttp
    adaptive
    access_mms
    ftp
    bonjour
    vod_rtsp
    mux_
    sout_
    dvbsub
    scte18
    scte27
    svcdsub
    cvdsub
    ttml
    stl
    vobsub
    "''',
        "buildMobileVLCKit.sh: extended module blacklist",
    )

    # 8. Build only arm64 for iPhoneSimulator (skip x86_64 simulator).
    text = replace_once(
        text,
        '''            if [ "$IOS" = "yes" ]; then
                if [ "$PLATFORM" = "iphonesimulator" ]; then
                    buildLibVLC "x86_64" "Simulator"
                    buildLibVLC "aarch64" "Simulator"''',
        '''            if [ "$IOS" = "yes" ]; then
                if [ "$PLATFORM" = "iphonesimulator" ]; then
                    buildLibVLC "aarch64" "Simulator"''',
        "buildMobileVLCKit.sh: skip x86_64 simulator libvlc build",
    )

    # 9. Keep arch="aarch64" in collect_symbols_and_libraries (do not switch to x86_64).
    text = replace_once(
        text,
        '''    # arm64 got the lowest number of modules
    arch="aarch64"
    if [ "$FARCH" != "all" ];then
        arch="$FARCH"
    elif [ "$BUILD_SIMULATOR" = "yes" ]; then
        arch="x86_64"
    fi''',
        '''    # arm64 device + arm64 simulator share the same module set
    arch="aarch64"
    if [ "$FARCH" != "all" ];then
        arch="$FARCH"
    fi''',
        "buildMobileVLCKit.sh: collect_symbols_and_libraries arch",
    )

    # 10. Assert device and simulator plugin sets match before generating xcconfig.
    text = replace_once(
        text,
        r'''        for i in $SIMULATORARCHS
        do
            actual_arch=`get_actual_arch $i`
            SIMULATORLDFLAGS+="\$(PROJECT_DIR)/libvlc/vlc/install-"$OSSTYLE"Simulator/$actual_arch/lib/vlc/plugins/$file "
        done''',
        r'''        for i in $SIMULATORARCHS
        do
            actual_arch=`get_actual_arch $i`
            if [ ! -f "install-${OSSTYLE}Simulator/$actual_arch/lib/vlc/plugins/$file" ]; then
                echo "ERROR: simulator plugin missing: install-${OSSTYLE}Simulator/$actual_arch/lib/vlc/plugins/$file" >&2
                exit 1
            fi
            SIMULATORLDFLAGS+="\$(PROJECT_DIR)/libvlc/vlc/install-"$OSSTYLE"Simulator/$actual_arch/lib/vlc/plugins/$file "
        done''',
        "buildMobileVLCKit.sh: verify simulator plugin parity",
    )

    path.write_text(text, encoding="utf-8")


def patch_ffmpeg_rules(path: Path) -> None:
    text = path.read_text(encoding="utf-8")

    # 1. Remove libgsm from FFMPEGCONF and DEPS_ffmpeg.
    text = replace_once(
        text,
        "\t--enable-libgsm \\\n",
        "",
        "ffmpeg/rules.mak: drop --enable-libgsm",
    )
    text = replace_once(
        text,
        "DEPS_ffmpeg = zlib $(DEPS_zlib) gsm $(DEPS_gsm)\n",
        "DEPS_ffmpeg = zlib $(DEPS_zlib)\n",
        "ffmpeg/rules.mak: drop gsm dep",
    )

    # 2. Remove libopenjpeg from FFMPEGCONF and DEPS_ffmpeg.
    text = replace_once(
        text,
        '''ifndef USE_LIBAV
FFMPEGCONF += \\
\t--enable-libopenjpeg
DEPS_ffmpeg += openjpeg
endif''',
        '''ifndef USE_LIBAV
# Raft trimmed build: omit libopenjpeg.
endif''',
        "ffmpeg/rules.mak: drop libopenjpeg",
    )

    # 3. Restrict FFmpeg to the allowlisted demuxers/decoders/parsers/bsfs for Raft's VLC containers.
    #    Note: --disable-everything precedes the --enable-* flags; Opus decoding stays on VLC's
    #    libopus plugin because VLC's MKV demuxer packs A_OPUS headers with xiph_PackHeaders.
    text = replace_once(
        text,
        '''\t--disable-libvpx \\
\t--enable-bsf=vp9_superframe''',
        '''\t--disable-libvpx \\
\t--disable-everything \\
\t--enable-small \\
\t--enable-demuxer=matroska,flv,mpegts,mpegps,ogg,mov \\
\t--enable-decoder=h264,hevc,vp8,vp9,mpeg2video,mpeg4,flv,h263,vp6,vp6f,vp6a,mjpeg,aac,aac_latm,mp3,mp2,mp1,ac3,eac3,vorbis,flac,alac,pcm_s16le,pcm_s16be,pcm_s24le,pcm_s32le,pcm_f32le,pcm_u8,pcm_mulaw,pcm_alaw \\
\t--enable-parser=h264,hevc,vp8,vp9,av1,mpegvideo,mpeg4video,aac,aac_latm,mpegaudio,opus,vorbis,flac,ac3 \\
\t--enable-bsf=vp9_superframe,h264_mp4toannexb,hevc_mp4toannexb,aac_adtstoasc,extract_extradata,av1_frame_split,av1_metadata \\
\t--enable-protocol=file,pipe''',
        "ffmpeg/rules.mak: allowlisted FFmpeg components",
    )

    path.write_text(text, encoding="utf-8")


def patch_dolt_m4(path: Path) -> None:
    """Allow doltlibtool to handle --tag=OBJC/--tag=OBJCXX emitted by automake 1.20+."""
    text = path.read_text(encoding="utf-8")
    text = replace_once(
        text,
        "        --tag=CC|--tag=CXX) tagok=true ;;\n",
        "        --tag=CC|--tag=CXX|--tag=OBJC|--tag=OBJCXX) tagok=true ;;\n",
        "m4/dolt.m4: accept OBJC/OBJCXX tags",
    )
    path.write_text(text, encoding="utf-8")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "vlckit_dir",
        type=Path,
        help="Path to the checked-out VLCKit 3.7.5 repository (with libvlc/vlc checked out and patched)",
    )
    args = parser.parse_args()

    build_script = args.vlckit_dir / "buildMobileVLCKit.sh"
    ffmpeg_rules = args.vlckit_dir / "libvlc/vlc/contrib/src/ffmpeg/rules.mak"
    dolt_m4 = args.vlckit_dir / "libvlc/vlc/m4/dolt.m4"

    if not build_script.is_file():
        print(f"ERROR: missing {build_script}", file=sys.stderr)
        return 1
    if not ffmpeg_rules.is_file():
        print(f"ERROR: missing {ffmpeg_rules}", file=sys.stderr)
        return 1
    if not dolt_m4.is_file():
        print(f"ERROR: missing {dolt_m4}", file=sys.stderr)
        return 1

    patch_build_script(build_script)
    patch_ffmpeg_rules(ffmpeg_rules)
    patch_dolt_m4(dolt_m4)
    print(f"Patched {build_script}")
    print(f"Patched {ffmpeg_rules}")
    print(f"Patched {dolt_m4}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
