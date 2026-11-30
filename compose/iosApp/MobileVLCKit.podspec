# Local CocoaPods specification for Raft's size-trimmed dynamic MobileVLCKit build
# (#wg-mobile-sync:#220, third_party/mobilevlckit-3.7.5/README.md).
#
# Built reproducibly from upstream VideoLAN VLCKit 3.7.5 (a213fd11) / libvlc 3.0.x (6de05adc)
# via .github/workflows/mobilevlckit-trimmed.yml (publish run 46352049697) and hosted publicly on
# maven.artifacts.botiverse.dev with sha256 pinned below.
Pod::Spec.new do |s|
  s.name             = 'MobileVLCKit'
  s.version          = '3.7.5-raft.1'
  s.summary          = 'MobileVLCKit is an Objective-C wrapper for libvlc external interface on iOS (Raft trimmed build).'
  s.homepage         = 'https://code.videolan.org/videolan/VLCKit'
  s.license          = { :type => 'LGPL v2.1', :file => 'COPYING.txt' }
  s.documentation_url = 'https://wiki.videolan.org/VLCKit/'
  s.authors          = { 'VideoLAN' => 'videolan@videolan.org' }
  s.platform         = :ios, '15.0'
  s.source           = {
    :http => 'https://maven.artifacts.botiverse.dev/build/raft/third-party/mobilevlckit/3.7.5-raft.1/mobilevlckit-3.7.5-raft.1.zip',
    :sha256 => '297b1674f2748b5b7b34dc34fa48edcb7e9a89eb99113d9ec777afaef40be121',
  }
  s.ios.vendored_frameworks = 'MobileVLCKit.xcframework'
  s.frameworks       = [
    'QuartzCore',
    'CoreText',
    'AVFoundation',
    'Security',
    'CFNetwork',
    'AudioToolbox',
    'OpenGLES',
    'CoreGraphics',
    'VideoToolbox',
    'CoreMedia',
  ]
  s.libraries        = ['c++', 'z', 'bz2', 'iconv']
  s.requires_arc     = false
  s.pod_target_xcconfig = {
    'CLANG_CXX_LANGUAGE_STANDARD' => 'c++14',
    'CLANG_CXX_LIBRARY' => 'libc++',
  }
end
