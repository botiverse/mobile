package build.raft.app.data

import java.text.Normalizer

internal actual fun normalizeUnicodeNfc(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFC)
