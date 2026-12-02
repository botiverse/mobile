package build.raft.app.contract

/**
 * The shared personal dictionary vectors on Kotlin/Native: the iOS simulator run picks only
 * `*IosTest` classes, so this inherits every case of [VoiceDictationDictionaryVectorTest] (JS regex
 * semantics and NFC ported by hand must agree on iOS as on the JVM).
 */
class VoiceDictationDictionaryVectorIosTest : VoiceDictationDictionaryVectorTest()
