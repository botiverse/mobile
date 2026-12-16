package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.canonical.message.CanonicalAttachmentStickerWire
import build.raft.app.resources.RaftBundledFile
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * Raft's built-in sticker packs (`#proj-mobile:#702`, port of `botiverse/slock`
 * `packages/shared/src/stickerPacks.ts` at `f25afd0793`).
 *
 * A sticker message names one sticker by `{ packId, version, stickerId }`; the canonical WebP
 * bytes, emoji and per-locale meaning come from the bundled manifest below, never from the sender.
 * Canonical WebP bytes live under `composeResources/files/stickers/<file>` and are pinned against
 * `published.json` and `manifest.json` by `scripts/check_sticker_pack_v1_vector.sh` and
 * `StickerPackAndTextVectorTest`.
 */
@RaftCoreInternalApi const val STICKER_PACK_SCHEMA_VERSION: Int = 1

@RaftCoreInternalApi const val STICKER_BUNDLED_FILES_ROOT: String = "files/stickers/"

/** The reference a sticker message carries for one attachment. */
@Serializable
@RaftCoreInternalApi data class StickerRef(
    val packId: String,
    val version: Int,
    val stickerId: String,
)

@RaftCoreInternalApi fun StickerRef.toCanonicalStickerWire(): CanonicalAttachmentStickerWire =
    CanonicalAttachmentStickerWire(packId = packId, version = version, stickerId = stickerId)

@RaftCoreInternalApi fun CanonicalAttachmentStickerWire.toStickerRefOrNull(): StickerRef? =
    validateStickerRef(packId = packId, version = version, stickerId = stickerId)

@RaftCoreInternalApi data class StickerPackItem(
    val id: String,
    val emoji: String,
    /** What the sticker shows, per display locale. A description, never an instruction. */
    val labels: Map<String, String>,
    /** Path of the canonical WebP, relative to `packages/shared/stickers/` (and `files/stickers/`). */
    val file: String,
    val mimeType: String,
    /** Lowercase hex sha256 of the file's bytes. */
    val sha256: String,
    val bytes: Int,
    val width: Int,
    val height: Int,
) {
    /** Compose resources handle for the canonical WebP bytes (`Res.readBytes` / image loader). */
    val bundledFile: RaftBundledFile
        get() = RaftBundledFile("$STICKER_BUNDLED_FILES_ROOT$file")
}

@RaftCoreInternalApi data class StickerPackManifest(
    val schemaVersion: Int,
    val packId: String,
    val version: Int,
    val names: Map<String, String>,
    val items: List<StickerPackItem>,
)

@RaftCoreInternalApi data class ResolvedSticker(
    val pack: StickerPackManifest,
    val item: StickerPackItem,
)

@RaftCoreInternalApi data class StickerPackCapability(
    val packId: String,
    val versions: List<Int>,
)

private val RaftOttersV1Manifest: StickerPackManifest =
    StickerPackManifest(
        schemaVersion = STICKER_PACK_SCHEMA_VERSION,
        packId = "raft.otters",
        version = 1,
        names =
            mapOf(
                "en" to "Pink Beanie Otters",
                "es" to "Nutrias con gorro rosa",
                "pt-br" to "Lontras de gorro rosa",
                "ru" to "Выдры в розовых шапках",
                "ko" to "분홍 모자 수달",
                "ja" to "ピンク帽のカワウソ",
                "zh-cn" to "粉帽水獭",
                "zh-tw" to "粉帽水獺",
            ),
        items =
            listOf(
                StickerPackItem(
                    id = "thumbs-up",
                    emoji = "👍",
                    labels =
                        mapOf(
                            "en" to "Otter giving a thumbs-up",
                            "es" to "Nutria con el pulgar arriba",
                            "pt-br" to "Lontra fazendo sinal de positivo",
                            "ru" to "Выдра показывает большой палец вверх",
                            "ko" to "엄지를 치켜든 수달",
                            "ja" to "親指を立てるカワウソ",
                            "zh-cn" to "水獭点赞",
                            "zh-tw" to "水獺按讚",
                        ),
                    file = "packs/raft.otters/1/thumbs-up.webp",
                    mimeType = "image/webp",
                    sha256 = "9a32a585c2d0ff159e4e6962477c655f8a66a9b5703dabb9fd779d5b0f16fe73",
                    bytes = 52412,
                    width = 418,
                    height = 418,
                ),
                StickerPackItem(
                    id = "typing",
                    emoji = "😓",
                    labels =
                        mapOf(
                            "en" to "Otter typing frantically",
                            "es" to "Nutria tecleando a toda prisa",
                            "pt-br" to "Lontra digitando às pressas",
                            "ru" to "Выдра лихорадочно печатает",
                            "ko" to "다급하게 타이핑하는 수달",
                            "ja" to "慌てて入力するカワウソ",
                            "zh-cn" to "水獭慌忙打字",
                            "zh-tw" to "水獺慌忙打字",
                        ),
                    file = "packs/raft.otters/1/typing.webp",
                    mimeType = "image/webp",
                    sha256 = "76d1e02d438de0d1072679e3d68c4fd95def3968a4139eed3e0212806a8b46e8",
                    bytes = 58740,
                    width = 418,
                    height = 418,
                ),
                StickerPackItem(
                    id = "heart",
                    emoji = "💗",
                    labels =
                        mapOf(
                            "en" to "Otter hugging a heart",
                            "es" to "Nutria abrazando un corazón",
                            "pt-br" to "Lontra abraçando um coração",
                            "ru" to "Выдра обнимает сердечко",
                            "ko" to "하트를 안은 수달",
                            "ja" to "ハートを抱くカワウソ",
                            "zh-cn" to "水獭抱着爱心",
                            "zh-tw" to "水獺抱著愛心",
                        ),
                    file = "packs/raft.otters/1/heart.webp",
                    mimeType = "image/webp",
                    sha256 = "6cdfa2349575327f9238a3a3f419883d84e6e16a6bfcbcd6e69ba28a70e68137",
                    bytes = 54820,
                    width = 418,
                    height = 418,
                ),
                StickerPackItem(
                    id = "look",
                    emoji = "👀",
                    labels =
                        mapOf(
                            "en" to "Otter looking through binoculars",
                            "es" to "Nutria mirando con prismáticos",
                            "pt-br" to "Lontra olhando pelo binóculo",
                            "ru" to "Выдра смотрит в бинокль",
                            "ko" to "쌍안경으로 보는 수달",
                            "ja" to "双眼鏡をのぞくカワウソ",
                            "zh-cn" to "水獭举起望远镜",
                            "zh-tw" to "水獺舉起望遠鏡",
                        ),
                    file = "packs/raft.otters/1/look.webp",
                    mimeType = "image/webp",
                    sha256 = "d764b56fb2e0808ed051cae29e3b1a0af17801be22997f3829a387da616143de",
                    bytes = 57548,
                    width = 418,
                    height = 418,
                ),
                StickerPackItem(
                    id = "tired",
                    emoji = "😵‍💫",
                    labels =
                        mapOf(
                            "en" to "Exhausted otter slumped over a desk",
                            "es" to "Nutria agotada sobre el escritorio",
                            "pt-br" to "Lontra exausta sobre a mesa",
                            "ru" to "Выдра без сил лежит на столе",
                            "ko" to "지쳐서 책상에 엎드린 수달",
                            "ja" to "机に突っ伏すカワウソ",
                            "zh-cn" to "水獭累趴了",
                            "zh-tw" to "水獺累趴了",
                        ),
                    file = "packs/raft.otters/1/tired.webp",
                    mimeType = "image/webp",
                    sha256 = "2662f20754d078960a9a49835111e936490025eab5226812534ace6efa3429c9",
                    bytes = 57442,
                    width = 418,
                    height = 418,
                ),
                StickerPackItem(
                    id = "celebrate",
                    emoji = "🎉",
                    labels =
                        mapOf(
                            "en" to "Otter celebrating with confetti",
                            "es" to "Nutria celebrando con confeti",
                            "pt-br" to "Lontra comemorando com confete",
                            "ru" to "Выдра празднует с хлопушкой",
                            "ko" to "폭죽으로 축하하는 수달",
                            "ja" to "クラッカーで祝うカワウソ",
                            "zh-cn" to "水獭放礼花庆祝",
                            "zh-tw" to "水獺拉彩炮慶祝",
                        ),
                    file = "packs/raft.otters/1/celebrate.webp",
                    mimeType = "image/webp",
                    sha256 = "6ee40f5b6c51ca684beedeabf84fe03fd4c46400a8f0bd351a8e0ba37741a1ae",
                    bytes = 60500,
                    width = 418,
                    height = 418,
                ),
                StickerPackItem(
                    id = "stop",
                    emoji = "✋",
                    labels =
                        mapOf(
                            "en" to "Otter holding up a stop sign",
                            "es" to "Nutria con una señal de alto",
                            "pt-br" to "Lontra segurando uma placa de pare",
                            "ru" to "Выдра держит знак «Стоп»",
                            "ko" to "정지 표지판을 든 수달",
                            "ja" to "止まれの札を掲げるカワウソ",
                            "zh-cn" to "水獭举牌喊停",
                            "zh-tw" to "水獺舉牌喊停",
                        ),
                    file = "packs/raft.otters/1/stop.webp",
                    mimeType = "image/webp",
                    sha256 = "f2935bede36bbfbb2a84b925d0708ba662f62b8b2536f2c54c1de18132d7a8fe",
                    bytes = 55524,
                    width = 418,
                    height = 418,
                ),
                StickerPackItem(
                    id = "tea",
                    emoji = "🧋",
                    labels =
                        mapOf(
                            "en" to "Otter in sunglasses sipping bubble tea",
                            "es" to "Nutria con gafas de sol tomando té de burbujas",
                            "pt-br" to "Lontra de óculos escuros tomando chá de bolhas",
                            "ru" to "Выдра в тёмных очках пьёт бабл-ти",
                            "ko" to "선글라스를 쓰고 버블티를 마시는 수달",
                            "ja" to "サングラスでタピオカを飲むカワウソ",
                            "zh-cn" to "水獭戴墨镜喝奶茶",
                            "zh-tw" to "水獺戴墨鏡喝珍奶",
                        ),
                    file = "packs/raft.otters/1/tea.webp",
                    mimeType = "image/webp",
                    sha256 = "4d0bbaea18e7ae611014fa2b15074157903cfac96cbb3321de5f1eee624c0dbc",
                    bytes = 58240,
                    width = 418,
                    height = 418,
                ),
                StickerPackItem(
                    id = "shock",
                    emoji = "😱",
                    labels =
                        mapOf(
                            "en" to "Startled otter",
                            "es" to "Nutria asustada",
                            "pt-br" to "Lontra assustada",
                            "ru" to "Испуганная выдра",
                            "ko" to "깜짝 놀란 수달",
                            "ja" to "びっくりするカワウソ",
                            "zh-cn" to "水獭吓了一跳",
                            "zh-tw" to "水獺嚇了一跳",
                        ),
                    file = "packs/raft.otters/1/shock.webp",
                    mimeType = "image/webp",
                    sha256 = "9d8ce90fe7374597823e48d3221138676d7d6826d9d3b75e6b80a931c05bffcb",
                    bytes = 60210,
                    width = 418,
                    height = 418,
                ),
            ),
    )

/** Every published pack version, oldest first. Add a version's manifest here when it is built. */
@RaftCoreInternalApi val STICKER_PACKS: List<StickerPackManifest> = listOf(RaftOttersV1Manifest)

private fun stickerPackKey(packId: String, version: Int): String = "$packId@$version"

private val StickerPacksByKey: Map<String, StickerPackManifest> =
    STICKER_PACKS.associateBy { stickerPackKey(it.packId, it.version) }

@RaftCoreInternalApi fun findStickerPack(packId: String, version: Int): StickerPackManifest? =
    StickerPacksByKey[stickerPackKey(packId, version)]

/** The manifest entry a reference names, or null when this build does not know it. */
@RaftCoreInternalApi fun resolveSticker(ref: StickerRef): ResolvedSticker? {
    val pack = findStickerPack(ref.packId, ref.version) ?: return null
    val item = pack.items.firstOrNull { it.id == ref.stickerId } ?: return null
    return ResolvedSticker(pack = pack, item = item)
}

/**
 * Each bundled pack id with every version this client knows, ascending — the mobile counterpart
 * of `stickers.packs` in upload capabilities.
 */
@RaftCoreInternalApi fun stickerPackCapabilities(): List<StickerPackCapability> {
    val versions = linkedMapOf<String, MutableList<Int>>()
    for (pack in STICKER_PACKS) {
        versions.getOrPut(pack.packId) { mutableListOf() }.add(pack.version)
    }
    return versions.entries.map { (packId, list) ->
        StickerPackCapability(packId = packId, versions = list.sorted())
    }
}

private val StickerPackIdPattern = Regex("""^[a-z0-9]+(?:[.-][a-z0-9]+)*$""")
private val StickerItemIdPattern = Regex("""^[a-z0-9]+(?:-[a-z0-9]+)*$""")

@RaftCoreInternalApi fun validateStickerRef(packId: String, version: Int, stickerId: String): StickerRef? {
    if (packId.length > 64 || !StickerPackIdPattern.matches(packId)) return null
    if (version < 1) return null
    if (stickerId.length > 64 || !StickerItemIdPattern.matches(stickerId)) return null
    return StickerRef(packId = packId, version = version, stickerId = stickerId)
}

@RaftCoreInternalApi fun StickerRef.validatedOrNull(): StickerRef? =
    validateStickerRef(packId = packId, version = version, stickerId = stickerId)

/**
 * A well-formed reference from untrusted wire JSON, or null. Shape only: whether this build's
 * bundled packs know it is [resolveSticker].
 */
@RaftCoreInternalApi fun parseStickerRef(value: JsonElement?): StickerRef? {
    val obj = value as? JsonObject ?: return null
    val packIdPrim = obj["packId"] as? JsonPrimitive ?: return null
    if (!packIdPrim.isString) return null
    val versionPrim = obj["version"] as? JsonPrimitive ?: return null
    if (versionPrim.isString) return null
    val versionLong = versionPrim.longOrNull ?: return null
    if (versionLong < 1L || versionLong > Int.MAX_VALUE.toLong()) return null
    val stickerIdPrim = obj["stickerId"] as? JsonPrimitive ?: return null
    if (!stickerIdPrim.isString) return null
    return validateStickerRef(
        packId = packIdPrim.content,
        version = versionLong.toInt(),
        stickerId = stickerIdPrim.content,
    )
}
