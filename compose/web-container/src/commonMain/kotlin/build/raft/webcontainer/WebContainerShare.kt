package build.raft.webcontainer

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** Maximum combined byte size across all files in one in-page `navigator.share` request (100 MiB). */
const val WEB_CONTAINER_SHARE_MAX_BYTES: Long = 100L * 1024L * 1024L

/** Maximum number of files accepted in one in-page `navigator.share` request. */
const val WEB_CONTAINER_SHARE_MAX_FILES: Int = 64

/** Maximum concurrent in-flight share requests tracked per page. */
const val WEB_CONTAINER_SHARE_MAX_PENDING: Int = 4

/** Idle timeout after which a silent in-flight share is aborted (`AbortError`). */
const val WEB_CONTAINER_SHARE_IDLE_TIMEOUT_MS: Long = 2L * 60L * 1_000L

/** Default cache subdirectory for staged Android share files when the host does not override it. */
const val DEFAULT_WEB_CONTAINER_SHARE_STAGING_DIR_NAME: String = "web-share-files"

/** Maximum lifetime of staged share entries before sweeping. */
const val WEB_CONTAINER_SHARE_STAGING_MAX_AGE_MS: Long = 24L * 60L * 60L * 1_000L

/** Maximum number of staged share entries retained in the staging directory. */
const val WEB_CONTAINER_SHARE_STAGING_MAX_ENTRIES: Int = 16

internal const val WEB_CONTAINER_SHARE_MAX_FILE_NAME_UTF8_BYTES: Int = 200
private const val WEB_CONTAINER_SHARE_MAX_EXTENSION_CHARS: Int = 16
private const val WEB_CONTAINER_SHARE_RESERVED_CHARS: String = "<>:\"|?*"
private const val WEB_CONTAINER_SHARE_MESSAGE_PREFIX: String = "{\"k\":\"share-"
private val WebContainerShareStagingEntryPattern =
    Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
private val WebContainerShareGenericMimeTypes =
    setOf(
        "application/octet-stream",
        "binary/octet-stream",
        "application/binary",
        "application/unknown",
        "application/x-download",
        "application/force-download",
        "application/download",
    )

/**
 * Web Share API (Level 2, including `files`) shim for hosted Android WebViews that lack native
 * `navigator.share` / `navigator.canShare`.
 *
 * Installed at document start in the page's trusted origin, top frame only: `navigator.canShare`
 * answers synchronously, and `navigator.share` streams each `Blob`/`File` in 384 KiB base64 chunks
 * over [portName] (`window.raftContainerDownloadPort`), waiting for `window.__raftShareAck(id)`
 * between chunks so neither side buffers a whole file in memory, then settles via
 * `window.__raftShareSettle(id, errorName)`.
 */
internal fun buildWebContainerShareShimScript(
    portName: String = WEB_CONTAINER_DOWNLOAD_PORT_NAME,
    maxBytes: Long = WEB_CONTAINER_SHARE_MAX_BYTES,
): String =
    "(function(){if(window.__raftShareSettle)return;" +
        "try{if(window.top!==window)return;}catch(e){return;}" +
        "var n=navigator;" +
        "if(typeof n.share==='function'&&typeof n.canShare==='function')return;" +
        "var port=function(){return window.$portName;};" +
        "var pending={},seq=0,active=null;" +
        "function isFile(f){return typeof Blob!=='undefined'&&f instanceof Blob;}" +
        "function canShare(d){if(!d||typeof d!=='object'||!port())return false;" +
        "var f=d.files;if(f!==undefined&&f!==null){if(!f.length||f.length>$WEB_CONTAINER_SHARE_MAX_FILES)return false;var total=0;" +
        "for(var i=0;i<f.length;i++){if(!isFile(f[i]))return false;total+=f[i].size;}return total<=$maxBytes;}" +
        "return typeof d.url==='string'||typeof d.text==='string'||typeof d.title==='string';}" +
        "function err(name,msg){var e;try{e=new DOMException(msg,name);}catch(x){e=new Error(msg);e.name=name;}return e;}" +
        "function settle(id,name){var p=pending[id];if(!p)return;delete pending[id];if(active===id)active=null;" +
        "if(name)p.rej(err(name,'Share failed'));else p.res();}" +
        "Object.defineProperty(window,'__raftShareSettle',{value:settle,writable:false,configurable:false});" +
        "Object.defineProperty(window,'__raftShareAck',{value:function(id){var p=pending[id];" +
        "if(p&&p.next){var f=p.next;p.next=null;f();}},writable:false,configurable:false});" +
        "n.canShare=canShare;" +
        "n.share=function(d){return new Promise(function(res,rej){" +
        "if(active!==null){rej(err('InvalidStateError','A share is already in progress'));return;}" +
        "var ua=n.userActivation;if(ua&&ua.isActive===false){rej(err('NotAllowedError','Sharing needs a user gesture'));return;}" +
        "if(!canShare(d)){rej(new TypeError('Cannot share this data'));return;}" +
        "var p=port(),id='s'+(++seq)+'_'+Date.now(),files=d.files?Array.prototype.slice.call(d.files):[];" +
        "var entry={res:res,rej:rej,next:null};pending[id]=entry;active=id;" +
        "function post(o){o.s=id;try{p.postMessage(JSON.stringify(o));return true;}catch(x){settle(id,'DataError');return false;}}" +
        "if(!post({k:'share-start',title:typeof d.title==='string'?d.title:'',text:typeof d.text==='string'?d.text:''," +
        "url:typeof d.url==='string'?d.url:'',files:files.map(function(f){return{name:f.name||'',type:f.type||'',size:f.size};})}))return;" +
        "var fi=0,off=0,ci=0,size=393216;" +
        "function next(){if(pending[id]!==entry)return;if(fi>=files.length){post({k:'share-end'});return;}var f=files[fi];" +
        "if(off>=f.size){fi++;off=0;ci=0;next();return;}" +
        "var fr=new FileReader();fr.onload=function(){if(pending[id]!==entry)return;var s=String(fr.result);var c=s.lastIndexOf(',');" +
        "entry.next=function(){ci++;off+=size;next();};" +
        "post({k:'share-chunk',f:fi,i:ci,d:c>=0?s.substring(c+1):''});};" +
        "fr.onerror=function(){if(pending[id]!==entry)return;post({k:'share-error'});settle(id,'DataError');};" +
        "fr.readAsDataURL(f.slice(off,Math.min(off+size,f.size)));}next();});};})();"

/** Settles an in-page `navigator.share` Promise (`errorName == null` resolves; otherwise rejects). */
internal fun buildWebContainerShareSettleScript(id: String, errorName: String?): String {
    val idLiteral = JsonPrimitive(id).toString()
    val errorLiteral = if (errorName == null) "null" else JsonPrimitive(errorName).toString()
    return "(function(){var s=window.__raftShareSettle;if(s)s($idLiteral,$errorLiteral);})();"
}

/** Acknowledges the last received chunk for share [id] so the page sends the next chunk. */
internal fun buildWebContainerShareAckScript(id: String): String {
    val idLiteral = JsonPrimitive(id).toString()
    return "(function(){var a=window.__raftShareAck;if(a)a($idLiteral);})();"
}

/** One staged file received from an in-page `navigator.share` call. */
class WebContainerShareFile(
    val name: String,
    val mimeType: String,
    val size: Long,
)

/** Complete in-page `navigator.share` payload ready to hand to the platform share sheet. */
class WebContainerShareRequest(
    val id: String,
    val title: String,
    val text: String,
    val url: String,
    val files: List<WebContainerShareFile>,
)

/** Outcome emitted by [WebContainerShareReceiver] as share chunks arrive. */
internal sealed interface WebContainerShareSignal {
    data class Ack(val id: String) : WebContainerShareSignal

    class Ready(val request: WebContainerShareRequest) : WebContainerShareSignal

    data class Failed(val id: String, val errorName: String, val reason: String) : WebContainerShareSignal
}

/** Sink receiving streamed share bytes off the UI thread. */
internal interface WebContainerShareSink {
    fun open(id: String, fileNames: List<String>)

    fun append(id: String, fileIndex: Int, bytes: ByteArray)

    fun discard(id: String)
}

/** Constant-time prefix check distinguishing share messages from download-read messages on the shared port. */
internal fun webContainerIsShareMessage(raw: String): Boolean = raw.startsWith(WEB_CONTAINER_SHARE_MESSAGE_PREFIX)

/** Validates a share id generated by [buildWebContainerShareShimScript] (letters, digits, `_`, 1..64 chars). */
internal fun webContainerShareIdIsValid(id: String): Boolean =
    id.length in 1..64 && id.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' }

/**
 * Stateful, single-threaded receiver for chunked `navigator.share` messages. Streams every decoded
 * chunk straight to [sink] with strict file/chunk ordering, pre-decode size bounds, max pending
 * eviction, and idle expiry.
 */
internal class WebContainerShareReceiver(
    private val sink: WebContainerShareSink,
    private val nowMillis: () -> Long,
    private val maxBytes: Long = WEB_CONTAINER_SHARE_MAX_BYTES,
    private val maxFiles: Int = WEB_CONTAINER_SHARE_MAX_FILES,
    private val idleTimeoutMs: Long = WEB_CONTAINER_SHARE_IDLE_TIMEOUT_MS,
) {
    private val json = Json { ignoreUnknownKeys = true }

    private class Pending(
        val title: String,
        val text: String,
        val url: String,
        val names: List<String>,
        val types: List<String>,
        val sizes: List<Long>,
        var lastMessageAt: Long,
    ) {
        val received = LongArray(sizes.size)
        val nextChunk = IntArray(sizes.size)
        var nextFile: Int = 0
    }

    private val pending = LinkedHashMap<String, Pending>()

    val pendingCount: Int get() = pending.size

    fun accept(raw: String): List<WebContainerShareSignal>? {
        val message = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return null
        val kind = message.stringOrEmpty("k")
        if (!kind.startsWith("share-")) return null
        val now = nowMillis()
        val out = ArrayList<WebContainerShareSignal>()
        expireInto(now, out)
        val id = message.stringOrEmpty("s")
        if (id.isBlank()) return out
        if (!webContainerShareIdIsValid(id)) {
            if (id.length <= 128) out += WebContainerShareSignal.Failed(id, "DataError", "id")
            return out
        }
        when (kind) {
            "share-start" -> start(id, message, now, out)
            "share-chunk" -> chunk(id, message, now, out)
            "share-end" -> {
                val share = pending.remove(id) ?: return out
                if (share.sizes.indices.any { share.received[it] != share.sizes[it] }) {
                    discard(id)
                    out += WebContainerShareSignal.Failed(id, "DataError", "size_mismatch")
                } else {
                    val files =
                        share.sizes.indices.map {
                            WebContainerShareFile(share.names[it], share.types[it], share.sizes[it])
                        }
                    out +=
                        WebContainerShareSignal.Ready(
                            WebContainerShareRequest(id, share.title, share.text, share.url, files),
                        )
                }
            }
            "share-error" -> if (pending.remove(id) != null) discard(id)
        }
        return out
    }

    fun expire(): List<WebContainerShareSignal> =
        ArrayList<WebContainerShareSignal>().also { expireInto(nowMillis(), it) }

    fun abortAll(reason: String = "closed"): List<WebContainerShareSignal> {
        val ids = pending.keys.toList()
        pending.clear()
        return ids.map { id ->
            discard(id)
            WebContainerShareSignal.Failed(id, "AbortError", reason)
        }
    }

    private fun expireInto(now: Long, out: MutableList<WebContainerShareSignal>) {
        val expired = pending.filter { (_, share) -> now - share.lastMessageAt > idleTimeoutMs }.keys.toList()
        expired.forEach { id ->
            pending.remove(id)
            discard(id)
            out += WebContainerShareSignal.Failed(id, "AbortError", "expired")
        }
    }

    private fun start(id: String, message: JsonObject, now: Long, out: MutableList<WebContainerShareSignal>) {
        if (pending.containsKey(id)) return fail(id, "restart", out)
        val files = message["files"] as? JsonArray
        val count = files?.size ?: 0
        if (count > maxFiles) return fail(id, "too_many_files", out)
        val names = ArrayList<String>(count)
        val types = ArrayList<String>(count)
        val sizes = ArrayList<Long>(count)
        val used = HashSet<String>()
        var total = 0L
        for (index in 0 until count) {
            val file = files?.getOrNull(index) as? JsonObject ?: return fail(id, "file_meta", out)
            val size = (file["size"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull ?: -1L
            if (size < 0L) return fail(id, "file_meta", out)
            if (size > maxBytes || size > maxBytes - total) return fail(id, "too_large", out)
            total += size
            val type = file.stringOrEmpty("type")
            names += webContainerShareFileName(file.stringOrEmpty("name"), type, used)
            types += type
            sizes += size
        }
        while (pending.size >= WEB_CONTAINER_SHARE_MAX_PENDING) {
            val oldest = pending.keys.first()
            pending.remove(oldest)
            discard(oldest)
            out += WebContainerShareSignal.Failed(oldest, "AbortError", "evicted")
        }
        if (count > 0 && runCatching { sink.open(id, names) }.isFailure) return fail(id, "stage_open", out)
        pending[id] =
            Pending(
                title = message.stringOrEmpty("title"),
                text = message.stringOrEmpty("text"),
                url = message.stringOrEmpty("url"),
                names = names,
                types = types,
                sizes = sizes,
                lastMessageAt = now,
            )
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun chunk(id: String, message: JsonObject, now: Long, out: MutableList<WebContainerShareSignal>) {
        val share = pending[id] ?: return
        share.lastMessageAt = now
        val file = (message["f"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull ?: -1
        if (file < share.nextFile || file >= share.sizes.size) return fail(id, "chunk_order", out)
        if (file > share.nextFile && (share.nextFile until file).any { share.received[it] != share.sizes[it] }) {
            return fail(id, "chunk_order", out)
        }
        share.nextFile = file
        val chunkIndex = (message["i"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull ?: -1
        if (chunkIndex != share.nextChunk[file]) return fail(id, "chunk_order", out)
        val data = message.stringOrEmpty("d")
        val remaining = share.sizes[file] - share.received[file]
        if (data.length.toLong() / 4L * 3L - 2L > remaining) return fail(id, "size_mismatch", out)
        val bytes = runCatching { Base64.decode(data) }.getOrNull() ?: return fail(id, "chunk_decode", out)
        if (bytes.isEmpty()) return fail(id, "chunk_decode", out)
        if (bytes.size > remaining) return fail(id, "size_mismatch", out)
        if (runCatching { sink.append(id, file, bytes) }.isFailure) return fail(id, "stage_write", out)
        share.received[file] += bytes.size.toLong()
        share.nextChunk[file]++
        out += WebContainerShareSignal.Ack(id)
    }

    private fun fail(id: String, reason: String, out: MutableList<WebContainerShareSignal>) {
        pending.remove(id)
        discard(id)
        out += WebContainerShareSignal.Failed(id, "DataError", reason)
    }

    private fun discard(id: String) {
        runCatching { sink.discard(id) }
    }

    private fun JsonObject.stringOrEmpty(key: String): String =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull.orEmpty()
}

/** Sanitizes a shared file's display name into one safe, unique path component within 200 UTF-8 bytes. */
internal fun webContainerShareFileName(name: String, mimeType: String, used: MutableSet<String>): String {
    val sanitized = sanitizeShareFileComponent(name)
    val withExtension =
        if ('.' in sanitized) {
            sanitized
        } else {
            val ext = inferDownloadExtensionFromMime(mimeType)
            if (ext != null) truncateShareFileKeepingExtension("$sanitized.$ext", WEB_CONTAINER_SHARE_MAX_FILE_NAME_UTF8_BYTES) else sanitized
        }
    return webContainerShareUniqueName(withExtension, used)
}

internal fun webContainerShareUniqueName(name: String, used: MutableSet<String>): String {
    val safe = sanitizeShareFileComponent(name)
    if (used.add(safe.lowercase())) return safe
    val dot = safe.lastIndexOf('.').takeIf { it > 0 && safe.length - it <= WEB_CONTAINER_SHARE_MAX_EXTENSION_CHARS + 1 } ?: safe.length
    val stem = safe.substring(0, dot)
    val extension = safe.substring(dot)
    var index = 2
    while (true) {
        val suffix = " ($index)$extension"
        val candidate =
            webContainerShareUtf8Prefix(
                stem,
                WEB_CONTAINER_SHARE_MAX_FILE_NAME_UTF8_BYTES - suffix.encodeToByteArray().size,
            ) + suffix
        if (used.add(candidate.lowercase())) return candidate
        index++
    }
}

private fun sanitizeShareFileComponent(raw: String): String {
    val leaf = raw.substringAfterLast('/').substringAfterLast('\\')
    val cleaned =
        buildString(leaf.length) {
            leaf.forEach { ch ->
                val isControl = ch in '\u0000'..'\u001f' || ch in '\u007f'..'\u009f'
                append(if (isControl || ch in WEB_CONTAINER_SHARE_RESERVED_CHARS) '_' else ch)
            }
        }.trim().trimStart('.').trimEnd('.', ' ')
    val chosen = cleaned.ifBlank { "download" }
    return truncateShareFileKeepingExtension(chosen, WEB_CONTAINER_SHARE_MAX_FILE_NAME_UTF8_BYTES)
}

private fun truncateShareFileKeepingExtension(name: String, maxBytes: Int): String {
    if (name.encodeToByteArray().size <= maxBytes) return name
    val dot = name.lastIndexOf('.')
    val suffix = if (dot > 0 && name.length - dot <= WEB_CONTAINER_SHARE_MAX_EXTENSION_CHARS + 1) name.substring(dot) else ""
    val stem = if (suffix.isEmpty()) name else name.substring(0, dot)
    val budget = (maxBytes - suffix.encodeToByteArray().size).coerceAtLeast(1)
    val prefix = webContainerShareUtf8Prefix(stem, budget).trimEnd('.', ' ').ifEmpty { "download" }
    return prefix + suffix
}

private fun webContainerShareUtf8Prefix(text: String, maxBytes: Int): String {
    if (text.encodeToByteArray().size <= maxBytes) return text
    var used = 0
    var index = 0
    while (index < text.length) {
        val step = if (text[index].isHighSurrogate() && index + 1 < text.length) 2 else 1
        val bytes = text.substring(index, index + step).encodeToByteArray().size
        if (used + bytes > maxBytes) break
        used += bytes
        index += step
    }
    return text.substring(0, index)
}

internal fun webContainerShareNormalizedMimeType(mimeType: String?): String? =
    mimeType
        ?.substringBefore(';')
        ?.trim()
        ?.lowercase()
        ?.takeIf { type ->
            val slash = type.indexOf('/')
            slash > 0 && slash < type.length - 1 && type.indexOf('/', slash + 1) < 0 &&
                type.none { it.isWhitespace() }
        }

internal fun webContainerShareResolveMimeType(
    displayName: String,
    mimeType: String?,
    typeForExtension: (String) -> String?,
): String {
    val normalized = webContainerShareNormalizedMimeType(mimeType)
    if (normalized != null && normalized !in WebContainerShareGenericMimeTypes) return normalized
    val dot = displayName.lastIndexOf('.')
    val extension =
        if (dot > 0 && dot < displayName.length - 1) displayName.substring(dot + 1).lowercase() else null
    val fromExtension = extension?.let { runCatching { typeForExtension(it) }.getOrNull() }
    return webContainerShareNormalizedMimeType(fromExtension) ?: normalized ?: "application/octet-stream"
}

/** Chooses the Android `Intent.type` across one or more normalized MIME types. */
internal fun webContainerShareIntentType(mimeTypes: List<String>): String {
    val distinct = mimeTypes.distinct()
    distinct.singleOrNull()?.let { return it }
    val major = distinct.map { it.substringBefore('/') }.distinct().singleOrNull()?.takeIf { it.isNotBlank() && it != "*" }
    return if (major != null) "$major/*" else "*/*"
}

internal fun webContainerShareStagingIsEntryName(name: String): Boolean =
    name.matches(WebContainerShareStagingEntryPattern)

/** Staged `<uuid>` entries to prune by age and max-entries ceiling before staging a new share. */
internal fun webContainerShareStaleStagingEntries(
    entries: List<Pair<String, Long>>,
    nowMillis: Long,
    maxAgeMs: Long = WEB_CONTAINER_SHARE_STAGING_MAX_AGE_MS,
    maxEntries: Int = WEB_CONTAINER_SHARE_STAGING_MAX_ENTRIES,
): List<String> {
    val own = entries.filter { webContainerShareStagingIsEntryName(it.first) }
    val (kept, expired) = own.partition { (nowMillis - it.second).coerceAtLeast(0L) <= maxAgeMs }
    val overflow = kept.sortedByDescending { it.second }.drop(maxEntries.coerceAtLeast(0))
    return (expired + overflow).map { it.first }
}

/** Plain text body for a text-only share (`text` + `url` deduplicated, falling back to `title`). */
internal fun webContainerShareText(title: String, text: String, url: String): String =
    listOf(text, url).filter { it.isNotBlank() }.distinct().joinToString("\n").ifBlank { title }
