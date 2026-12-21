#!/usr/bin/env bash
# Fails unless a built iOS .app carries the KaTeX fonts of latex-fonts-katex.
#
#   check_ios_math_fonts.sh APP_PATH | --self-test
#
# :ui-cmp:syncComposeResourcesForXcodeApp copies them (compose.ios.resources.sync=false: the Compose
# plugin does not). Without any one of them the renderer never gets its fonts and every formula stays
# as source text, with no crash and no other failing test.
set -euo pipefail

FONT_DIR=compose-resources/composeResources/com.hrm.latex.fonts.katex.resources/font
# The faces latex-renderer loads (KatexFontResources.kt); it needs all of them.
FONTS="ams_regular caligraphic_bold caligraphic_regular fraktur_bold fraktur_regular main_bold
main_bolditalic main_italic main_regular math_bolditalic math_italic sansserif_bold sansserif_italic
sansserif_regular script_regular size1_regular size2_regular size3_regular size4_regular typewriter_regular"

check() {
  local app="$1" missing=0 name
  [ -d "$app" ] || { echo "::error::no app at $app" >&2; return 1; }
  for name in $FONTS; do
    [ -s "$app/$FONT_DIR/katex_$name.ttf" ] || { echo "::error::KaTeX font missing from the app: $FONT_DIR/katex_$name.ttf" >&2; missing=1; }
  done
  [ "$missing" = 0 ] || return 1
  echo "KaTeX fonts in $app:"
  ls -l "$app/$FONT_DIR"
}

self_test() {
  local tmp name
  tmp="$(mktemp -d)"
  trap 'rm -rf "$tmp"' RETURN
  mkdir -p "$tmp/Raft.app/$FONT_DIR"
  for name in $FONTS; do echo ttf > "$tmp/Raft.app/$FONT_DIR/katex_$name.ttf"; done
  check "$tmp/Raft.app" >/dev/null || { echo "self-test: a complete app was refused" >&2; return 1; }
  rm "$tmp/Raft.app/$FONT_DIR/katex_size3_regular.ttf"
  if check "$tmp/Raft.app" >/dev/null 2>&1; then echo "self-test: an app without one font passed" >&2; return 1; fi
  rm -r "$tmp/Raft.app/compose-resources"
  if check "$tmp/Raft.app" >/dev/null 2>&1; then echo "self-test: an app without the fonts passed" >&2; return 1; fi
  echo "check_ios_math_fonts self-test passed"
}

case "${1:-}" in
  --self-test) self_test ;;
  "") echo "usage: check_ios_math_fonts.sh APP_PATH | --self-test" >&2; exit 2 ;;
  *) check "$1" ;;
esac
