package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.raftAvatarDiagnosticsHash

import build.raft.app.data.runtimeform.v2.runtimeFormV2ServerError
import build.raft.app.data.runtimeform.v2.withRuntimeFormV2
import build.raft.app.model.AgentStatus
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.RuntimeModelConfig
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.RaftWorkspaceFileKind
import build.raft.app.model.RaftWorkspaceNode
import build.raft.app.network.MultipartFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlin.time.TimeSource

private val memberRepositoryJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

private fun PlatformFile.toAgentAvatarMultipartFile(): MultipartFile =
    MultipartFile(
        name = "avatar",
        fileName = fileName,
        mimeType = mimeType ?: "application/octet-stream",
        bytes = bytes,
        fileRef = fileRef,
        sizeBytes = sizeBytes
    )

/** [RaftNetworkClient.requestBytes]'s default cap on a body kept in memory. */
const val RAFT_NETWORK_BYTES_DEFAULT_MAX: Int = 16 * 1024 * 1024

/** [RaftNetworkClient.requestBytes]'s answer: [bytes] only for a 2xx read in full. */
class HomeNetworkBytesResponse(
    val code: Int,
    val bytes: ByteArray? = null,
    /** The media type, without parameters, lower case (`image/png`); null when not sent. */
    val contentType: String? = null,
) {
    val isSuccessful: Boolean
        get() = code in 200..299 && bytes != null
}

interface RaftNetworkClient {
    /**
     * Current API base URL this client targets (e.g. `https://api.raft.build/api/` or
     * `https://api-aws-staging.botiverse.dev/api/`), read dynamically so runtime environment
     * switches take effect immediately. Null when a test double does not declare one.
     */
    fun currentApiBaseUrl(): String? = null

    suspend fun request(
        priority: DataRequestPriority,
        path: String,
        method: String = "GET",
        query: List<Pair<String, String>> = emptyList(),
        serverIdOverride: ServerId? = null,
        bodyText: String? = null
    ): HomeNetworkResponse

    /**
     * [request] with a per-attempt HTTP transport timeout ([perAttemptTimeoutMillis]).
     * Auth refresh (proactive or reactive 401) runs outside this budget so a slow wake-up
     * token refresh never starves the HTTP request itself, and a transport timeout returns a
     * structured timeout response (emitting `mobile.http.client`) instead of a silent
     * coroutine cancellation (`#proj-mobile:#269`).
     */
    suspend fun requestWithPerAttemptTimeout(
        priority: DataRequestPriority,
        path: String,
        perAttemptTimeoutMillis: Long,
        method: String = "GET",
        query: List<Pair<String, String>> = emptyList(),
        serverIdOverride: ServerId? = null,
        bodyText: String? = null,
    ): HomeNetworkResponse =
        request(
            priority = priority,
            path = path,
            method = method,
            query = query,
            serverIdOverride = serverIdOverride,
            bodyText = bodyText,
        )

    /**
     * [request] with extra request headers (e.g. `Accept-Language`). Auth and server-binding headers
     * still come from the client and win over a same-named extra header. Clients that cannot send
     * extra headers fall back to the plain request.
     */
    suspend fun requestWithHeaders(
        priority: DataRequestPriority,
        path: String,
        headers: Map<String, String>,
        method: String = "GET",
        query: List<Pair<String, String>> = emptyList(),
        serverIdOverride: ServerId? = null,
        bodyText: String? = null
    ): HomeNetworkResponse =
        request(
            priority = priority,
            path = path,
            method = method,
            query = query,
            serverIdOverride = serverIdOverride,
            bodyText = bodyText
        )

    /**
     * [request] for a server-verified idempotent write or read-like POST (for example
     * `POST actions/:id/close`, `POST channels/:id/read`, `POST channels/saved/check`, or
     * `POST v2/messages` carrying a non-blank `randomId`). Routes through the transport's
     * idempotent retry path on both Android (OkHttp `retryOnConnectionFailure(true)`) and iOS
     * (Darwin connection-lost / fresh-session retry), while preserving write cache invalidation
     * and mutation lifecycle semantics.
     */
    suspend fun requestIdempotent(
        priority: DataRequestPriority,
        path: String,
        method: String = "POST",
        query: List<Pair<String, String>> = emptyList(),
        serverIdOverride: ServerId? = null,
        bodyText: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): HomeNetworkResponse =
        if (headers.isEmpty()) {
            request(
                priority = priority,
                path = path,
                method = method,
                query = query,
                serverIdOverride = serverIdOverride,
                bodyText = bodyText,
            )
        } else {
            requestWithHeaders(
                priority = priority,
                path = path,
                headers = headers,
                method = method,
                query = query,
                serverIdOverride = serverIdOverride,
                bodyText = bodyText,
            )
        }

    /**
     * Account-scoped authenticated request without an `X-Server-Id` header (e.g. `GET /api/me/badge`).
     * Works even before a server is selected. Clients that do not distinguish account-scoped calls
     * fall back to [request] / [requestWithHeaders].
     */
    suspend fun requestAccountScoped(
        priority: DataRequestPriority,
        path: String,
        method: String = "GET",
        query: List<Pair<String, String>> = emptyList(),
        headers: Map<String, String> = emptyMap(),
        bodyText: String? = null,
    ): HomeNetworkResponse =
        if (headers.isEmpty()) {
            request(
                priority = priority,
                path = path,
                method = method,
                query = query,
                serverIdOverride = null,
                bodyText = bodyText,
            )
        } else {
            requestWithHeaders(
                priority = priority,
                path = path,
                headers = headers,
                method = method,
                query = query,
                serverIdOverride = null,
                bodyText = bodyText,
            )
        }

    suspend fun requestRawAbsoluteUrl(
        priority: DataRequestPriority,
        url: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        bodyText: String? = null
    ): HomeNetworkResponse =
        HomeNetworkResponse(code = 501, bodyText = null)

    /**
     * An authenticated GET of a binary body (an image an API route serves, e.g. an Artifact's
     * screenshot), authenticated and bound to the Server as [request] is. The body is kept in
     * memory, so it is read only up to [maxBytes]: a larger one fails (code 0). Clients that cannot
     * read binary bodies answer 501.
     */
    suspend fun requestBytes(
        priority: DataRequestPriority,
        path: String,
        serverIdOverride: ServerId? = null,
        maxBytes: Int = RAFT_NETWORK_BYTES_DEFAULT_MAX,
    ): HomeNetworkBytesResponse =
        HomeNetworkBytesResponse(code = 501)

    /**
     * [requestBytes] with extra request headers (the feedback attachment route's
     * `X-Raft-Client-Kind`). Auth and server-binding headers still come from the client and win
     * over a same-named extra header. Clients that cannot send extra headers fall back to the
     * plain read.
     */
    suspend fun requestBytesWithHeaders(
        priority: DataRequestPriority,
        path: String,
        headers: Map<String, String>,
        serverIdOverride: ServerId? = null,
        maxBytes: Int = RAFT_NETWORK_BYTES_DEFAULT_MAX,
    ): HomeNetworkBytesResponse =
        requestBytes(priority = priority, path = path, serverIdOverride = serverIdOverride, maxBytes = maxBytes)

    /** Server-authoritative direct attachment-session operations. */
    suspend fun createAttachmentUploadSession(
        priority: DataRequestPriority,
        request: AttachmentUploadSessionCreateRequest,
        serverIdOverride: ServerId? = null,
    ): HomeNetworkResponse = authorityBindingRequiredResponse()

    suspend fun completeAttachmentUploadSession(
        priority: DataRequestPriority,
        uploadId: String,
        serverIdOverride: ServerId? = null,
    ): HomeNetworkResponse = authorityBindingRequiredResponse()

    suspend fun cancelAttachmentUploadSession(
        priority: DataRequestPriority,
        uploadId: String,
        serverIdOverride: ServerId? = null,
    ): HomeNetworkResponse = authorityBindingRequiredResponse()

    suspend fun statusAttachmentUploadSession(
        priority: DataRequestPriority,
        uploadId: String,
        serverIdOverride: ServerId? = null,
    ): HomeNetworkResponse = authorityBindingRequiredResponse()

    suspend fun listActiveAttachmentUploadSessions(
        priority: DataRequestPriority,
        channelId: ChannelId,
        serverIdOverride: ServerId? = null,
    ): HomeNetworkResponse = authorityBindingRequiredResponse()

    suspend fun getAttachmentUploadSessionParts(
        priority: DataRequestPriority,
        uploadId: String,
        serverIdOverride: ServerId? = null,
    ): HomeNetworkResponse = authorityBindingRequiredResponse()

    suspend fun getAttachmentUploadPartUrls(
        priority: DataRequestPriority,
        uploadId: String,
        partNumbers: List<Int>,
        serverIdOverride: ServerId? = null,
    ): HomeNetworkResponse = authorityBindingRequiredResponse()

    suspend fun putAttachmentUploadPartBytes(
        priority: DataRequestPriority,
        part: AttachmentUploadPartUrl,
        bytes: ByteArray,
        onUploadProgress: ((build.raft.app.network.RaftWireTransferProgress) -> Unit)? = null,
    ): HomeNetworkResponse = authorityBindingRequiredResponse()

    suspend fun putAttachmentUploadPartFileRange(
        priority: DataRequestPriority,
        part: AttachmentUploadPartUrl,
        file: PlatformFile,
        offsetBytes: Long,
        lengthBytes: Long,
        onUploadProgress: ((build.raft.app.network.RaftWireTransferProgress) -> Unit)? = null,
    ): HomeNetworkResponse = authorityBindingRequiredResponse()

    suspend fun computeAttachmentUploadFileHeadSha256(
        file: PlatformFile,
        headBytes: Long,
    ): String? = null

    /**
     * Release a completed, unsent draft attachment (`DELETE /api/attachments/:id/draft`,
     * botiverse/slock #17244) with a 15 s whole-call budget.
     */
    suspend fun discardDraftAttachment(
        priority: DataRequestPriority,
        attachmentId: String,
        serverIdOverride: ServerId? = null,
    ): HomeNetworkResponse =
        request(
            priority = priority,
            path = "attachments/${attachmentId.trim()}/draft",
            method = "DELETE",
            serverIdOverride = serverIdOverride,
        )

    suspend fun putAttachmentUploadBytes(
        priority: DataRequestPriority,
        upload: AttachmentUploadSessionPut,
        bytes: ByteArray,
        onUploadProgress: ((build.raft.app.network.RaftWireTransferProgress) -> Unit)? = null,
    ): HomeNetworkResponse = authorityBindingRequiredResponse()

    suspend fun putAttachmentUploadFile(
        priority: DataRequestPriority,
        upload: AttachmentUploadSessionPut,
        file: PlatformFile,
        onUploadProgress: ((build.raft.app.network.RaftWireTransferProgress) -> Unit)? = null,
    ): HomeNetworkResponse = authorityBindingRequiredResponse()

    /**
     * Resolve the authoritative local length before a direct-session create request.  This is a
     * local platform operation, but it remains on the same bound network-client seam so a route
     * or account transition cannot race file admission.
     */
    suspend fun prepareAttachmentUploadFile(
        file: PlatformFile,
    ): RaftPlatformFilePreparationResult =
        RaftPlatformFilePreparationResult.Rejected("auth_authority_binding_required")

    suspend fun uploadAttachments(
        priority: DataRequestPriority,
        channelId: ChannelId,
        files: List<MultipartFile>
    ): HomeNetworkResponse =
        HomeNetworkResponse(code = 501, bodyText = null)

    /**
     * A multipart `POST` of [path] (an API route that takes a form, e.g. `product-feedback`): the
     * form [fields] in order, then [files]. A file given as a [MultipartFile.fileRef] is streamed
     * from the platform file resolver. [headers] are extra request headers (the feedback route's
     * `X-Raft-Client-Kind`); auth and server-binding headers still come from the client and win
     * over a same-named extra header. [serverIdOverride] binds the request to that server
     * (`X-Server-Id`), as [request]'s does. Clients that cannot send multipart bodies answer 501.
     */
    suspend fun requestMultipartWithHeaders(
        priority: DataRequestPriority,
        path: String,
        headers: Map<String, String>,
        fields: Map<String, String>,
        files: List<MultipartFile>,
        serverIdOverride: ServerId? = null,
    ): HomeNetworkResponse =
        HomeNetworkResponse(code = 501, bodyText = null)

    suspend fun uploadAccountAvatar(
        priority: DataRequestPriority,
        file: MultipartFile
    ): HomeNetworkResponse =
        HomeNetworkResponse(code = 501, bodyText = null)

    suspend fun uploadAgentAvatar(
        priority: DataRequestPriority,
        agentId: MemberId,
        file: MultipartFile
    ): HomeNetworkResponse =
        HomeNetworkResponse(code = 501, bodyText = null)

    suspend fun uploadServerAvatar(
        priority: DataRequestPriority,
        serverId: String,
        file: MultipartFile
    ): HomeNetworkResponse =
        HomeNetworkResponse(code = 501, bodyText = null)

    suspend fun uploadConnectedAppLogo(
        priority: DataRequestPriority,
        clientRecordId: String,
        file: MultipartFile
    ): HomeNetworkResponse =
        HomeNetworkResponse(code = 501, bodyText = null)
}

@RaftCoreInternalApi fun interface ProgressiveAttachmentNetworkClient {
    suspend fun uploadAttachmentsWithProgress(
        priority: DataRequestPriority,
        channelId: ChannelId,
        files: List<MultipartFile>,
        onProgress: (build.raft.app.network.RaftWireTransferProgress) -> Unit
    ): HomeNetworkResponse
}

/** Optional legacy-upload extension that sends the `videoEncoding` multipart field when advertised. */
@RaftCoreInternalApi interface VideoEncodingAttachmentNetworkClient {
    suspend fun uploadAttachmentsWithVideoEncoding(
        priority: DataRequestPriority,
        channelId: ChannelId,
        files: List<MultipartFile>,
        videoEncoding: String?,
        onProgress: ((build.raft.app.network.RaftWireTransferProgress) -> Unit)? = null,
    ): HomeNetworkResponse
}

@RaftCoreInternalApi interface AuthorityBoundRaftNetworkClient {
    suspend fun requestBound(
        priority: DataRequestPriority,
        path: String,
        method: String = "GET",
        query: List<Pair<String, String>> = emptyList(),
        serverIdOverride: ServerId? = null,
        bodyText: String? = null,
        expectedAuthority: RaftExpectedAuthBinding
    ): HomeNetworkResponse

    /** [requestBound] with extra request headers; see [RaftNetworkClient.requestWithHeaders]. */
    suspend fun requestBoundWithHeaders(
        priority: DataRequestPriority,
        path: String,
        headers: Map<String, String>,
        method: String = "GET",
        query: List<Pair<String, String>> = emptyList(),
        serverIdOverride: ServerId? = null,
        bodyText: String? = null,
        expectedAuthority: RaftExpectedAuthBinding
    ): HomeNetworkResponse =
        requestBound(
            priority = priority,
            path = path,
            method = method,
            query = query,
            serverIdOverride = serverIdOverride,
            bodyText = bodyText,
            expectedAuthority = expectedAuthority
        )

    /** [requestBound] for a server-verified idempotent write; see [RaftNetworkClient.requestIdempotent]. */
    suspend fun requestBoundIdempotent(
        priority: DataRequestPriority,
        path: String,
        method: String = "POST",
        query: List<Pair<String, String>> = emptyList(),
        serverIdOverride: ServerId? = null,
        bodyText: String? = null,
        headers: Map<String, String> = emptyMap(),
        expectedAuthority: RaftExpectedAuthBinding,
    ): HomeNetworkResponse =
        if (headers.isEmpty()) {
            requestBound(
                priority = priority,
                path = path,
                method = method,
                query = query,
                serverIdOverride = serverIdOverride,
                bodyText = bodyText,
                expectedAuthority = expectedAuthority,
            )
        } else {
            requestBoundWithHeaders(
                priority = priority,
                path = path,
                headers = headers,
                method = method,
                query = query,
                serverIdOverride = serverIdOverride,
                bodyText = bodyText,
                expectedAuthority = expectedAuthority,
            )
        }

    suspend fun uploadAttachmentsBound(
        priority: DataRequestPriority,
        channelId: ChannelId,
        files: List<MultipartFile>,
        expectedAuthority: RaftExpectedAuthBinding
    ): HomeNetworkResponse

    suspend fun createAttachmentUploadSessionBound(
        priority: DataRequestPriority,
        request: AttachmentUploadSessionCreateRequest,
        expectedAuthority: RaftExpectedAuthBinding,
    ): HomeNetworkResponse = HomeNetworkResponse(code = 501, bodyText = null)

    suspend fun completeAttachmentUploadSessionBound(
        priority: DataRequestPriority,
        uploadId: String,
        expectedAuthority: RaftExpectedAuthBinding,
    ): HomeNetworkResponse = HomeNetworkResponse(code = 501, bodyText = null)

    suspend fun cancelAttachmentUploadSessionBound(
        priority: DataRequestPriority,
        uploadId: String,
        expectedAuthority: RaftExpectedAuthBinding,
    ): HomeNetworkResponse = HomeNetworkResponse(code = 501, bodyText = null)

    suspend fun statusAttachmentUploadSessionBound(
        priority: DataRequestPriority,
        uploadId: String,
        expectedAuthority: RaftExpectedAuthBinding,
    ): HomeNetworkResponse = HomeNetworkResponse(code = 501, bodyText = null)

    suspend fun listActiveAttachmentUploadSessionsBound(
        priority: DataRequestPriority,
        channelId: ChannelId,
        expectedAuthority: RaftExpectedAuthBinding,
    ): HomeNetworkResponse = HomeNetworkResponse(code = 501, bodyText = null)

    suspend fun getAttachmentUploadSessionPartsBound(
        priority: DataRequestPriority,
        uploadId: String,
        expectedAuthority: RaftExpectedAuthBinding,
    ): HomeNetworkResponse = HomeNetworkResponse(code = 501, bodyText = null)

    suspend fun getAttachmentUploadPartUrlsBound(
        priority: DataRequestPriority,
        uploadId: String,
        partNumbers: List<Int>,
        expectedAuthority: RaftExpectedAuthBinding,
    ): HomeNetworkResponse = HomeNetworkResponse(code = 501, bodyText = null)

    suspend fun putAttachmentUploadPartBytesBound(
        priority: DataRequestPriority,
        part: AttachmentUploadPartUrl,
        bytes: ByteArray,
        expectedAuthority: RaftExpectedAuthBinding,
        onUploadProgress: ((build.raft.app.network.RaftWireTransferProgress) -> Unit)? = null,
    ): HomeNetworkResponse = HomeNetworkResponse(code = 501, bodyText = null)

    suspend fun putAttachmentUploadPartFileRangeBound(
        priority: DataRequestPriority,
        part: AttachmentUploadPartUrl,
        file: PlatformFile,
        offsetBytes: Long,
        lengthBytes: Long,
        expectedAuthority: RaftExpectedAuthBinding,
        onUploadProgress: ((build.raft.app.network.RaftWireTransferProgress) -> Unit)? = null,
    ): HomeNetworkResponse = HomeNetworkResponse(code = 501, bodyText = null)

    suspend fun computeAttachmentUploadFileHeadSha256Bound(
        file: PlatformFile,
        headBytes: Long,
        expectedAuthority: RaftExpectedAuthBinding,
    ): String? = null

    suspend fun discardDraftAttachmentBound(
        priority: DataRequestPriority,
        attachmentId: String,
        expectedAuthority: RaftExpectedAuthBinding,
    ): HomeNetworkResponse =
        requestBound(
            priority = priority,
            path = "attachments/${attachmentId.trim()}/draft",
            method = "DELETE",
            serverIdOverride = ServerId(expectedAuthority.serverId),
            expectedAuthority = expectedAuthority,
        )

    /** Presigned PUTs carry no bearer token, but are still fenced to the captured route authority. */
    suspend fun putAttachmentUploadBytesBound(
        priority: DataRequestPriority,
        upload: AttachmentUploadSessionPut,
        bytes: ByteArray,
        expectedAuthority: RaftExpectedAuthBinding,
        onUploadProgress: ((build.raft.app.network.RaftWireTransferProgress) -> Unit)? = null,
    ): HomeNetworkResponse = HomeNetworkResponse(code = 501, bodyText = null)

    suspend fun putAttachmentUploadFileBound(
        priority: DataRequestPriority,
        upload: AttachmentUploadSessionPut,
        file: PlatformFile,
        expectedAuthority: RaftExpectedAuthBinding,
        onUploadProgress: ((build.raft.app.network.RaftWireTransferProgress) -> Unit)? = null,
    ): HomeNetworkResponse = HomeNetworkResponse(code = 501, bodyText = null)

    suspend fun prepareAttachmentUploadFileBound(
        file: PlatformFile,
        expectedAuthority: RaftExpectedAuthBinding,
    ): RaftPlatformFilePreparationResult =
        RaftPlatformFilePreparationResult.Rejected("auth_authority_binding_unsupported")
}

/**
 * A request-only repository client pinned to one captured authenticated route
 * receipt. Every JSON request reaches the auth middleware with the same
 * account/token/server witness; unsupported carriers fail closed before I/O.
 */
@RaftCoreInternalApi fun RaftNetworkClient.boundTo(expectedAuthority: RaftExpectedAuthBinding): RaftNetworkClient {
    val bound = this as? AuthorityBoundRaftNetworkClient
    return object : RaftNetworkClient {
        override fun currentApiBaseUrl(): String? =
            expectedAuthority.environmentId?.trim()?.takeIf { it.isNotEmpty() }
                ?: this@boundTo.currentApiBaseUrl()

        override suspend fun request(
            priority: DataRequestPriority,
            path: String,
            method: String,
            query: List<Pair<String, String>>,
            serverIdOverride: ServerId?,
            bodyText: String?
        ): HomeNetworkResponse =
            bound?.requestBound(
                priority = priority,
                path = path,
                method = method,
                query = query,
                serverIdOverride = serverIdOverride,
                bodyText = bodyText,
                expectedAuthority = expectedAuthority
            ) ?: authorityBindingUnsupportedResponse()

        override suspend fun requestWithHeaders(
            priority: DataRequestPriority,
            path: String,
            headers: Map<String, String>,
            method: String,
            query: List<Pair<String, String>>,
            serverIdOverride: ServerId?,
            bodyText: String?
        ): HomeNetworkResponse =
            bound?.requestBoundWithHeaders(
                priority = priority,
                path = path,
                headers = headers,
                method = method,
                query = query,
                serverIdOverride = serverIdOverride,
                bodyText = bodyText,
                expectedAuthority = expectedAuthority
            ) ?: authorityBindingUnsupportedResponse()

        override suspend fun requestIdempotent(
            priority: DataRequestPriority,
            path: String,
            method: String,
            query: List<Pair<String, String>>,
            serverIdOverride: ServerId?,
            bodyText: String?,
            headers: Map<String, String>,
        ): HomeNetworkResponse =
            bound?.requestBoundIdempotent(
                priority = priority,
                path = path,
                method = method,
                query = query,
                serverIdOverride = serverIdOverride,
                bodyText = bodyText,
                headers = headers,
                expectedAuthority = expectedAuthority,
            ) ?: authorityBindingUnsupportedResponse()

        // An absolute URL (a signed attachment URL) carries no session token, so there is no
        // authority to bind. Without this the interface default answered 501 before any I/O and
        // File Preview's raw text fallback always failed (Hands f1e17cd5, a `.tsv`).
        override suspend fun requestRawAbsoluteUrl(
            priority: DataRequestPriority,
            url: String,
            method: String,
            headers: Map<String, String>,
            bodyText: String?
        ): HomeNetworkResponse =
            this@boundTo.requestRawAbsoluteUrl(
                priority = priority,
                url = url,
                method = method,
                headers = headers,
                bodyText = bodyText
            )

        override suspend fun uploadAttachments(
            priority: DataRequestPriority,
            channelId: ChannelId,
            files: List<MultipartFile>
        ): HomeNetworkResponse =
            bound?.uploadAttachmentsBound(
                priority = priority,
                channelId = channelId,
                files = files,
                expectedAuthority = expectedAuthority
            ) ?: authorityBindingUnsupportedResponse()

        override suspend fun createAttachmentUploadSession(
            priority: DataRequestPriority,
            request: AttachmentUploadSessionCreateRequest,
            serverIdOverride: ServerId?,
        ): HomeNetworkResponse =
            bound?.createAttachmentUploadSessionBound(priority, request, expectedAuthority)
                ?: authorityBindingUnsupportedResponse()

        override suspend fun completeAttachmentUploadSession(
            priority: DataRequestPriority,
            uploadId: String,
            serverIdOverride: ServerId?,
        ): HomeNetworkResponse =
            bound?.completeAttachmentUploadSessionBound(priority, uploadId, expectedAuthority)
                ?: authorityBindingUnsupportedResponse()

        override suspend fun cancelAttachmentUploadSession(
            priority: DataRequestPriority,
            uploadId: String,
            serverIdOverride: ServerId?,
        ): HomeNetworkResponse =
            bound?.cancelAttachmentUploadSessionBound(priority, uploadId, expectedAuthority)
                ?: authorityBindingUnsupportedResponse()

        override suspend fun statusAttachmentUploadSession(
            priority: DataRequestPriority,
            uploadId: String,
            serverIdOverride: ServerId?,
        ): HomeNetworkResponse =
            bound?.statusAttachmentUploadSessionBound(priority, uploadId, expectedAuthority)
                ?: authorityBindingUnsupportedResponse()

        override suspend fun listActiveAttachmentUploadSessions(
            priority: DataRequestPriority,
            channelId: ChannelId,
            serverIdOverride: ServerId?,
        ): HomeNetworkResponse =
            bound?.listActiveAttachmentUploadSessionsBound(priority, channelId, expectedAuthority)
                ?: authorityBindingUnsupportedResponse()

        override suspend fun getAttachmentUploadSessionParts(
            priority: DataRequestPriority,
            uploadId: String,
            serverIdOverride: ServerId?,
        ): HomeNetworkResponse =
            bound?.getAttachmentUploadSessionPartsBound(priority, uploadId, expectedAuthority)
                ?: authorityBindingUnsupportedResponse()

        override suspend fun getAttachmentUploadPartUrls(
            priority: DataRequestPriority,
            uploadId: String,
            partNumbers: List<Int>,
            serverIdOverride: ServerId?,
        ): HomeNetworkResponse =
            bound?.getAttachmentUploadPartUrlsBound(priority, uploadId, partNumbers, expectedAuthority)
                ?: authorityBindingUnsupportedResponse()

        override suspend fun putAttachmentUploadPartBytes(
            priority: DataRequestPriority,
            part: AttachmentUploadPartUrl,
            bytes: ByteArray,
            onUploadProgress: ((build.raft.app.network.RaftWireTransferProgress) -> Unit)?,
        ): HomeNetworkResponse =
            bound?.putAttachmentUploadPartBytesBound(priority, part, bytes, expectedAuthority, onUploadProgress)
                ?: authorityBindingUnsupportedResponse()

        override suspend fun putAttachmentUploadPartFileRange(
            priority: DataRequestPriority,
            part: AttachmentUploadPartUrl,
            file: PlatformFile,
            offsetBytes: Long,
            lengthBytes: Long,
            onUploadProgress: ((build.raft.app.network.RaftWireTransferProgress) -> Unit)?,
        ): HomeNetworkResponse =
            bound?.putAttachmentUploadPartFileRangeBound(
                priority,
                part,
                file,
                offsetBytes,
                lengthBytes,
                expectedAuthority,
                onUploadProgress,
            ) ?: authorityBindingUnsupportedResponse()

        override suspend fun computeAttachmentUploadFileHeadSha256(
            file: PlatformFile,
            headBytes: Long,
        ): String? =
            bound?.computeAttachmentUploadFileHeadSha256Bound(file, headBytes, expectedAuthority)

        override suspend fun discardDraftAttachment(
            priority: DataRequestPriority,
            attachmentId: String,
            serverIdOverride: ServerId?,
        ): HomeNetworkResponse =
            bound?.discardDraftAttachmentBound(priority, attachmentId, expectedAuthority)
                ?: authorityBindingUnsupportedResponse()

        override suspend fun putAttachmentUploadBytes(
            priority: DataRequestPriority,
            upload: AttachmentUploadSessionPut,
            bytes: ByteArray,
            onUploadProgress: ((build.raft.app.network.RaftWireTransferProgress) -> Unit)?,
        ): HomeNetworkResponse =
            bound?.putAttachmentUploadBytesBound(priority, upload, bytes, expectedAuthority, onUploadProgress)
                ?: authorityBindingUnsupportedResponse()

        override suspend fun putAttachmentUploadFile(
            priority: DataRequestPriority,
            upload: AttachmentUploadSessionPut,
            file: PlatformFile,
            onUploadProgress: ((build.raft.app.network.RaftWireTransferProgress) -> Unit)?,
        ): HomeNetworkResponse =
            bound?.putAttachmentUploadFileBound(priority, upload, file, expectedAuthority, onUploadProgress)
                ?: authorityBindingUnsupportedResponse()

        override suspend fun prepareAttachmentUploadFile(
            file: PlatformFile,
        ): RaftPlatformFilePreparationResult =
            bound?.prepareAttachmentUploadFileBound(file, expectedAuthority)
                ?: RaftPlatformFilePreparationResult.Rejected("auth_authority_binding_unsupported")
    }
}

@RaftCoreInternalApi fun authorityBindingUnsupportedResponse(): HomeNetworkResponse =
    HomeNetworkResponse(
        code = 409,
        bodyText = null,
        errorBodyText = """{"error":"auth_authority_binding_unsupported"}"""
    )

/** Direct upload sessions are reservation-bearing mutations and must never use a live route
 * selector without the captured account/server/environment witness. */
@RaftCoreInternalApi fun authorityBindingRequiredResponse(): HomeNetworkResponse =
    HomeNetworkResponse(
        code = 409,
        bodyText = null,
        errorBodyText = """{"error":"auth_authority_binding_required"}"""
    )

private suspend fun RaftNetworkClient.serverMembers(priority: DataRequestPriority, serverId: ServerId): HomeNetworkResponse =
    request(priority, "servers/${serverId.value}/members", serverIdOverride = serverId)

private suspend fun RaftNetworkClient.settingsAgents(
    priority: DataRequestPriority,
    serverId: ServerId? = null
): HomeNetworkResponse =
    request(priority, "agents", serverIdOverride = serverId)

private suspend fun RaftNetworkClient.settingsMachines(priority: DataRequestPriority, serverId: ServerId): HomeNetworkResponse =
    request(priority, "servers/${serverId.value}/machines", serverIdOverride = serverId)

private suspend fun RaftNetworkClient.updateAgent(
    priority: DataRequestPriority,
    agentId: MemberId,
    bodyText: String,
    query: List<Pair<String, String>> = emptyList()
): HomeNetworkResponse =
    request(priority, "agents/${agentId.value}", method = "PATCH", bodyText = bodyText, query = query)

/**
 * `GET /servers/:id/members/:memberId/profile`; with [channelId] (`?channelId=`, opened from that
 * channel) the answer carries `servers`, the person's servers in it (botiverse/slock
 * packages/server/src/routes/servers.ts). A channel the viewer cannot see is a 404.
 */
private suspend fun RaftNetworkClient.memberProfile(
    priority: DataRequestPriority,
    serverId: ServerId,
    memberId: MemberId,
    channelId: ChannelId? = null
): HomeNetworkResponse =
    request(
        priority,
        "servers/${serverId.value}/members/${memberId.value}/profile",
        serverIdOverride = serverId,
        query = channelId?.let { listOf("channelId" to it.value) }.orEmpty()
    )

private suspend fun RaftNetworkClient.agentDirectMessages(priority: DataRequestPriority, agentId: MemberId): HomeNetworkResponse =
    request(priority, "agents/${agentId.value}/agent-dms")

private suspend fun RaftNetworkClient.agentChannels(priority: DataRequestPriority, agentId: MemberId): HomeNetworkResponse =
    request(priority, "agents/${agentId.value}/channels")

private suspend fun RaftNetworkClient.reminders(
    priority: DataRequestPriority,
    ownerAgentId: MemberId,
    status: String = "scheduled"
): HomeNetworkResponse =
    request(priority, "reminders", query = listOf("ownerAgentId" to ownerAgentId.value, "status" to status))

private suspend fun RaftNetworkClient.reminderRuns(
    priority: DataRequestPriority,
    reminderId: String,
    before: String? = null,
    limit: Int = 20,
): HomeNetworkResponse {
    val query =
        buildList {
            add("limit" to limit.coerceIn(1, 50).toString())
            before?.trim()?.takeIf { it.isNotEmpty() }?.let { add("before" to it) }
        }
    return request(priority, "reminders/${reminderId.percentEncode()}/runs", query = query)
}

private suspend fun RaftNetworkClient.agentActivityLog(
    priority: DataRequestPriority,
    agentId: MemberId,
    limit: Int = 50
): HomeNetworkResponse =
    request(priority, "agents/${agentId.value}/activity-log", query = listOf("limit" to limit.toString()))

private suspend fun RaftNetworkClient.settingsMachineWorkspaces(
    priority: DataRequestPriority,
    serverId: ServerId,
    machineId: String
): HomeNetworkResponse =
    request(priority, "servers/${serverId.value}/machines/$machineId/workspaces", serverIdOverride = serverId)

private suspend fun RaftNetworkClient.agentWorkspaceFiles(
    priority: DataRequestPriority,
    agentId: MemberId,
    dirPath: String? = null
): HomeNetworkResponse =
    request(
        priority,
        "agents/${agentId.value}/workspace-files",
        query = listOfNotNull(dirPath?.let { "dirPath" to it })
    )

private suspend fun RaftNetworkClient.readAgentWorkspaceFile(
    priority: DataRequestPriority,
    agentId: MemberId,
    path: String
): HomeNetworkResponse =
    request(priority, "agents/${agentId.value}/workspace-files/read", query = listOf("path" to path))

private suspend fun RaftNetworkClient.agentSkills(priority: DataRequestPriority, agentId: MemberId): HomeNetworkResponse =
    request(priority, "agents/${agentId.value}/skills")

private suspend fun RaftNetworkClient.channelMembers(priority: DataRequestPriority, channelId: ChannelId): HomeNetworkResponse =
    request(priority, "channels/${channelId.value}/members")

private suspend fun RaftNetworkClient.addChannelMember(
    priority: DataRequestPriority,
    channelId: ChannelId,
    bodyText: String
): HomeNetworkResponse =
    request(priority, "channels/${channelId.value}/members", method = "POST", bodyText = bodyText)

private suspend fun RaftNetworkClient.addChannelMembersBatch(
    priority: DataRequestPriority,
    channelId: ChannelId,
    bodyText: String
): HomeNetworkResponse =
    request(priority, "channels/${channelId.value}/members/batch", method = "POST", bodyText = bodyText)

private suspend fun RaftNetworkClient.removeChannelMember(
    priority: DataRequestPriority,
    channelId: ChannelId,
    kind: MemberKind,
    memberId: MemberId
): HomeNetworkResponse =
    request(priority, "channels/${channelId.value}/members/${kind.channelMemberPathSegment}/${memberId.value}", method = "DELETE")

private suspend fun RaftNetworkClient.changeChannelMemberRole(
    priority: DataRequestPriority,
    request: ChangeChannelMemberRoleRequest
): HomeNetworkResponse =
    request(
        priority,
        changeChannelMemberRolePath(request),
        method = "PATCH",
        bodyText = buildSharedChangeChannelMemberRoleBody(request)
    )

class RealMemberRepository @RaftCoreInternalApi constructor(
    private val sessionStore: RaftAuthSessionStore,
    private val networkClient: RaftNetworkClient,
    private val warningLogger: (String) -> Unit = {},
    private val logger: (String) -> Unit = {},
    /** In-memory roster lookup (e.g. the shared server-members store); must never fetch. */
    private val cachedMembersProvider: (ServerId) -> List<MemberProfile> = { emptyList() },
    private val channelAuthorityStore: SharedChannelAuthorityStore?,
    /** Live agent activity lookup for Start timeout reconciliation (#triage:#922); null falls back to [RaftDataStoreRegistry]. */
    private val liveAgentActivityProvider: ((ServerId, MemberId) -> AgentStatus?)? = null,
) : MemberRepository {
    @OptIn(RaftCoreInternalApi::class)
    constructor(
        sessionStore: RaftAuthSessionStore,
        networkClient: RaftNetworkClient,
        warningLogger: (String) -> Unit = {},
        logger: (String) -> Unit = {},
        cachedMembersProvider: (ServerId) -> List<MemberProfile> = { emptyList() },
    ) : this(
        sessionStore = sessionStore,
        networkClient = networkClient,
        warningLogger = warningLogger,
        logger = logger,
        cachedMembersProvider = cachedMembersProvider,
        channelAuthorityStore = null,
        liveAgentActivityProvider = null,
    )
    private fun resolvedChannelAuthorityStore(): SharedChannelAuthorityStore? =
        channelAuthorityStore ?: RaftDataStoreRegistry.currentOrNull()?.channelAuthorityStore
    private fun resolvedLiveAgentActivity(serverId: ServerId, agentId: MemberId): AgentStatus? =
        liveAgentActivityProvider?.invoke(serverId, agentId)
            ?: RaftDataStoreRegistry.currentOrNull()?.currentLiveAgentActivity(serverId, agentId)
    private val agentsApiClient = RaftAgentsApiClient(
        transport = RaftAgentsNetworkApi(networkClient),
        diagnosticsLogger = { message -> logger("agents_api $message") }
    )
    private val integrationsApiClient = RaftIntegrationsActionsPushApiClient(
        transport = RaftIntegrationsActionsPushNetworkApi(networkClient)
    )
    private val agentLifecycleActionMutex = Mutex()
    private val agentLifecycleActionsInFlight = mutableSetOf<MemberId>()

    override suspend fun getMembers(priority: DataRequestPriority, serverId: ServerId): DataResult<MemberSnapshot> {
        val startedAt = TimeSource.Monotonic.markNow()
        val context = sessionStore.readSession()?.toNetworkServerContext(serverId) ?: return authRequired()
        // slock refuses a guest `GET /servers/:id/members` with 403 every time (routes/servers.ts:2516).
        // Check the live session role on every call (never cached; role may change) and preserve the
        // exact NoPermission result so the UI never mistakes a permission denial for an empty roster
        // (#proj-mobile:#750).
        if (isGuestServerRole(context.server.role)) {
            val guestDenied = guestServerMembersNoPermission()
            guestDenied.logMemberCounts(source = "server_members", serverId = serverId.value, logger = logger)
            return guestDenied
        }
        val result =
            executeMember(
                emptyReason = EmptyReason.NoMembers,
                block = { networkClient.serverMembers(priority, serverId) },
                source = "server_members",
                mapper = { bodyText ->
                    parseSharedServerMemberSnapshot(bodyText, context.server)
                        ?: throw IllegalStateException("Server members response missing member array")
                }
            )
        // When `servers/:id/members` does not return content (e.g. a non-guest 403, server error,
        // or blank body), agent and machine results would be discarded; do not issue them (#proj-mobile:#750).
        if (result !is DataResult.Content) {
            result.logMemberCounts(source = "server_members", serverId = serverId.value, logger = logger)
            return result
        }
        val agentResult =
            executeMember(
                emptyReason = EmptyReason.NoMembers,
                block = { networkClient.settingsAgents(priority, serverId) },
                source = "server_agents",
                mapper = { bodyText ->
                    parseSharedSettingsAgentsPartitioned(bodyText)
                        ?: throw IllegalStateException("Agents response missing agent array")
                }
            )
        val machineNameResult =
            executeMember(
                emptyReason = EmptyReason.NoMembers,
                block = { networkClient.settingsMachines(priority, serverId) },
                source = "server_agent_machines",
                mapper = { bodyText ->
                    parseSharedSettingsAgentMachineNames(bodyText)
                        ?: throw IllegalStateException("Machines response missing machines")
                }
            )
        val mergeStartedAt = TimeSource.Monotonic.markNow()
        val machineNames = (machineNameResult as? DataResult.Content)?.data.orEmpty()
        val parsedAgents = (agentResult as? DataResult.Content)?.data
        val agents = parsedAgents?.active.orEmpty().resolveComputerLabels(machineNames)
        val deletedAgents = parsedAgents?.deleted.orEmpty().resolveComputerLabels(machineNames)
        logAgentsWithoutComputer(logger, serverId, agents)
        val mergedMembers = (result.data.members + agents).distinctBy { it.memberKey }
        val mergeMs = mergeStartedAt.elapsedNow().inWholeMilliseconds
        logger(
            "repository_merge domain=members source=server_members serverId=${serverId.value} " +
                "humans=${result.data.members.size} agents=${agents.size} machines=${machineNames.size} " +
                "merged=${mergedMembers.size} mergeMs=$mergeMs " +
                "durationMs=${startedAt.elapsedNow().inWholeMilliseconds}"
        )
        val mergedResult =
            if (mergedMembers.isEmpty()) {
                DataResult.Empty(EmptyReason.NoMembers)
            } else {
                DataResult.Content(
                    result.data.copy(
                        members = mergedMembers,
                        deletedAgents = deletedAgents,
                    )
                )
            }
        mergedResult.logMemberCounts(source = "server_members", serverId = serverId.value, logger = logger)
        logger(
            "repository_agents_merge source=server_agents serverId=${serverId.value} result=${agentResult.memberResultName()} " +
                "agentsCount=${(agentResult as? DataResult.Content)?.data?.active?.count { it.kind == MemberKind.Agent } ?: 0} " +
                "durationMs=${startedAt.elapsedNow().inWholeMilliseconds}"
        )
        return mergedResult
    }

    override fun cachedMembers(serverId: ServerId): List<MemberProfile> = cachedMembersProvider(serverId)

    override suspend fun getServerAgents(priority: DataRequestPriority, serverId: ServerId): DataResult<List<MemberProfile>> {
        sessionStore.readSession()?.toNetworkServerContext(serverId) ?: return authRequired()
        return executeMember(
            emptyReason = EmptyReason.NoMembers,
            block = { networkClient.settingsAgents(priority, serverId) },
            source = "server_agents_only",
            mapper = { bodyText ->
                val parsed =
                    parseSharedSettingsAgentsPartitioned(bodyText)
                        ?: throw IllegalStateException("Agents response missing agent array")
                parsed.active + parsed.deleted
            }
        )
    }

    override suspend fun getMemberProfile(
        priority: DataRequestPriority,
        memberId: MemberId,
        serverId: ServerId?
    ): DataResult<MemberProfile> {
        val context = currentContext() ?: return authRequired()
        return getHumanProfile(
            priority = priority,
            memberId = memberId,
            serverId = serverId ?: context.server.id,
            source = "member_profile"
        )
    }

    override suspend fun getMemberProfileInChannel(
        priority: DataRequestPriority,
        memberId: MemberId,
        serverId: ServerId,
        channelId: ChannelId
    ): DataResult<MemberProfile> {
        currentContext() ?: return authRequired()
        return getHumanProfile(
            priority = priority,
            memberId = memberId,
            serverId = serverId,
            source = "member_profile_in_channel",
            channelId = channelId
        )
    }

    override suspend fun updateAgentProfile(
        priority: DataRequestPriority,
        request: AgentProfileUpdateRequest
    ): DataResult<MemberProfile> {
        currentContext() ?: return authRequired()
        val displayName = request.displayName.trim()
        val description = request.description?.trim()?.takeIf { it.isNotBlank() }
        if (displayName.isBlank()) return DataResult.Empty(EmptyReason.NoMembers)
        return executeMember(
            emptyReason = EmptyReason.NoMembers,
            block = {
                networkClient.updateAgent(
                    priority,
                    request.agentId,
                    buildSharedAgentProfileUpdateBody(
                        request.copy(displayName = displayName, description = description)
                    ),
                    // A runtime form v2 edit advertises the client capabilities like the form it came from.
                    query = if (request.runtimeFormV2 != null) runtimeFormV2ClientCapabilityQuery() else emptyList()
                )
            },
            source = "agent_profile_update",
            mapper = { bodyText ->
                // `configApply` rides along to the editor that saved (stores drop it).
                // So do a new description's link `warnings` (slock #15236).
                parseSharedAgentProfile(bodyText)?.copy(
                    configApply = parseSharedAgentConfigApply(bodyText),
                    configApplyNewSession = parseSharedAgentConfigApplyNewSession(bodyText),
                    descriptionLinkWarnings = parseSharedDescriptionLinkWarnings(bodyText),
                )
                    ?: throw IllegalStateException("Agent profile update response missing agent")
            }
        )
    }

    override suspend fun uploadAgentAvatar(
        priority: DataRequestPriority,
        request: AgentAvatarUploadRequest
    ): DataResult<MemberProfile> {
        currentContext() ?: return authRequired()
        return executeMember(
            emptyReason = EmptyReason.NoMembers,
            block = {
                networkClient.uploadAgentAvatar(
                    priority,
                    request.agentId,
                    request.file.toAgentAvatarMultipartFile()
                )
            },
            source = "agent_avatar_upload",
            mapper = { bodyText ->
                parseSharedAgentProfile(bodyText)
                    ?: throw IllegalStateException("Agent avatar upload response missing agent")
            }
        )
    }

    override suspend fun getAgentDetail(
        priority: DataRequestPriority,
        agentId: MemberId,
        scope: AgentDetailReadScope
    ): DataResult<AgentDetailSnapshot> {
        val context = currentContext() ?: return authRequired()
        // Never widen beyond either the caller's requested scope or the live session's current
        // role (e.g. a demotion to member or guest): fail closed to prevent 403 bursts.
        val effectiveScope =
            when {
                scope == AgentDetailReadScope.PublicProfile || isGuestServerRole(context.server.role) ->
                    AgentDetailReadScope.PublicProfile
                scope == AgentDetailReadScope.PrivateIfCreator || !serverRoleCanEditAgents(context.server.role) ->
                    AgentDetailReadScope.PrivateIfCreator
                else -> AgentDetailReadScope.Full
            }
        return when (effectiveScope) {
            AgentDetailReadScope.PublicProfile -> {
                // A Guest: the public profile only (web AgentDetailPanel `isBoundedPublicProjection`).
                // Every private section is a 403 `agent_directory_guest_forbidden` for it.
                agentsApiClient.publicAgentDetail(agentId)
            }
            AgentDetailReadScope.PrivateIfCreator ->
                getAgentDetailCreatorGated(priority, agentId, context)
            AgentDetailReadScope.Full ->
                getAgentDetailFull(priority, agentId)
        }
    }

    override suspend fun getAgentDetail(
        priority: DataRequestPriority,
        agentId: MemberId
    ): DataResult<AgentDetailSnapshot> {
        val context = currentContext() ?: return authRequired()
        return getAgentDetail(priority, agentId, agentDetailReadScopeFor(context.server.role))
    }

    private suspend fun getAgentDetailCreatorGated(
        priority: DataRequestPriority,
        agentId: MemberId,
        context: SharedNetworkServerContext,
    ): DataResult<AgentDetailSnapshot> = coroutineScope {
        val summary = agentsApiClient.agent(agentId)
        val summaryContent =
            when (summary) {
                is DataResult.Content -> summary.data
                is DataResult.NoPermission -> return@coroutineScope summary
                is DataResult.Error -> return@coroutineScope summary
                is DataResult.Empty -> return@coroutineScope summary
            }
        // Re-check live session after `GET /agents/:id` suspends so an account/server switch or
        // demotion to guest during the RTT never fires private requests under the wrong context.
        val liveContext = currentContext() ?: return@coroutineScope authRequired()
        val sameLiveViewer =
            liveContext.session.user.id == context.session.user.id &&
                liveContext.server.id == context.server.id &&
                !isGuestServerRole(liveContext.server.role)
        // Mirror slock `canInspectAgentPrivateSurfaces`: non-owner/non-admin viewers may read
        // private sections only when the canonical summary proves human creator authority.
        // Unknown or missing creator metadata stays fail-closed (no private calls).
        val canInspectPrivate =
            sameLiveViewer &&
                canInspectAgentPrivateSurfaces(
                    serverRole = null,
                    currentUserId = liveContext.session.user.id,
                    creatorType = summaryContent.creatorType,
                    creatorId = summaryContent.creatorId,
                    profileProjection = summaryContent.profileProjection,
                )
        if (!canInspectPrivate) {
            return@coroutineScope DataResult.Content(
                AgentDetailSnapshot(
                    agentId = agentId,
                    summary = summaryContent.toAgentDetailSummary(),
                    directMessages = emptyList(),
                    reminders = emptyList(),
                    activity = emptyList(),
                    privateSectionsOmitted = true,
                )
            )
        }
        val directMessagesRequest = async { getAgentDirectMessages(priority, agentId) }
        val channelsRequest = async { getAgentChannels(priority, agentId) }
        val remindersRequest = async { getAgentReminders(priority, agentId) }
        val activityLogRequest = async { getAgentActivityLog(priority, agentId) }
        val appLoginsRequest = async {
            getAgentAppLogins(priority, agentId).toAgentDetailAppLogins(agentId)
        }
        val externalStatusRequest =
            summaryContent
                .takeIf { it.isExternal }
                ?.let { async { agentsApiClient.agentExternalStatus(agentId).contentOrNull() } }
        val skillsRequest =
            summaryContent
                .takeIf { !it.machineId.isNullOrBlank() }
                ?.let { async { getAgentSkills(priority, agentId) } }
        assembleAgentDetailSnapshot(
            agentId = agentId,
            summary = summary,
            directMessages = directMessagesRequest.await(),
            channels = channelsRequest.await(),
            reminders = remindersRequest.await(),
            activity = mergeAgentActivity(
                agentId = agentId,
                logResult = activityLogRequest.await(),
                summary = summaryContent,
            ),
            externalStatus = externalStatusRequest?.await(),
            skills = skillsRequest?.await(),
            appLogins = appLoginsRequest.await(),
        )
    }

    private suspend fun getAgentDetailFull(
        priority: DataRequestPriority,
        agentId: MemberId
    ): DataResult<AgentDetailSnapshot> = coroutineScope {
        val summaryRequest = async { agentsApiClient.agent(agentId) }
        val directMessagesRequest = async { getAgentDirectMessages(priority, agentId) }
        val channelsRequest = async { getAgentChannels(priority, agentId) }
        val remindersRequest = async { getAgentReminders(priority, agentId) }
        val activityLogRequest = async { getAgentActivityLog(priority, agentId) }
        val appLoginsRequest = async {
            getAgentAppLogins(priority, agentId).toAgentDetailAppLogins(agentId)
        }

        val summary = summaryRequest.await()
        // A bounded public projection (`channel_summary`, a Guest's answer when the role was not
        // known up front) carries no private sections: ask none of the summary-gated ones.
        val summaryContent = summary.contentOrNull()
        val privateSummary = summaryContent?.takeIf { !isChannelSummaryProjection(it.profileProjection) }
        // React AgentDetailPanel parity: external setup/activity status is a
        // separate, per-agent, permission-gated request. Only external agents
        // are asked; 400/403/failure collapse to null (= not provided), never
        // to a "waiting for login" reading.
        val externalStatusRequest =
            privateSummary
                ?.takeIf { it.isExternal }
                ?.let { async { agentsApiClient.agentExternalStatus(agentId).contentOrNull() } }
        // Web AgentSkills parity (slock #17612): an agent with no Computer (machineId null)
        // has no skills Raft can read; skip GET /agents/:id/skills instead of triggering 409 machine_offline.
        val skillsRequest =
            privateSummary
                ?.takeIf { !it.machineId.isNullOrBlank() }
                ?.let { async { getAgentSkills(priority, agentId) } }
        assembleAgentDetailSnapshot(
            agentId = agentId,
            summary = summary,
            directMessages = directMessagesRequest.await(),
            channels = channelsRequest.await(),
            reminders = remindersRequest.await(),
            activity = mergeAgentActivity(
                agentId = agentId,
                logResult = activityLogRequest.await(),
                summary = summaryContent,
            ),
            externalStatus = externalStatusRequest?.await(),
            skills = skillsRequest?.await(),
            appLogins = appLoginsRequest.await(),
        )
    }

    private fun assembleAgentDetailSnapshot(
        agentId: MemberId,
        summary: DataResult<AgentSummary>,
        directMessages: DataResult<AgentDmSnapshot>,
        channels: DataResult<AgentChannelSnapshot>,
        reminders: DataResult<AgentReminderSnapshot>,
        activity: DataResult<AgentActivitySnapshot>,
        externalStatus: ExternalAgentStatusSnapshot?,
        skills: DataResult<AgentSkillsSnapshot>?,
        appLogins: AgentAppLoginSnapshot,
    ): DataResult<AgentDetailSnapshot> {
        val remindersSnapshot =
            when (reminders) {
                is DataResult.Content -> reminders.data
                is DataResult.Error ->
                    AgentReminderSnapshot(
                        agentId = agentId,
                        reminders = emptyList(),
                        loadState = AgentRemindersLoadState.Error,
                        error = reminders.error,
                    )
                else ->
                    AgentReminderSnapshot(
                        agentId = agentId,
                        reminders = emptyList(),
                        loadState = AgentRemindersLoadState.Loaded,
                    )
            }
        return when {
            summary is DataResult.Content ->
                DataResult.Content(
                    AgentDetailSnapshot(
                        agentId = agentId,
                        summary = summary.data.toAgentDetailSummary(),
                        directMessages = directMessages.contentOrNull()?.directMessages.orEmpty(),
                        channels = channels.contentOrNull()?.channels.orEmpty(),
                        reminders = remindersSnapshot.reminders,
                        remindersSnapshot = remindersSnapshot,
                        activity = activity.contentOrNull()?.activity.orEmpty(),
                        skills =
                            when (skills) {
                                is DataResult.Content -> skills.data
                                is DataResult.Error ->
                                    AgentSkillsSnapshot(
                                        agentId = agentId,
                                        state =
                                            if (skills.error.code == AGENT_SKILLS_MACHINE_OFFLINE_ERROR_CODE) {
                                                AgentSkillsState.ComputerOffline
                                            } else {
                                                AgentSkillsState.LoadFailed
                                            },
                                    )
                                else -> AgentSkillsSnapshot(agentId = agentId)
                            },
                        appLogins = appLogins,
                        externalStatus = externalStatus
                    )
                )
            summary is DataResult.NoPermission -> summary
            summary is DataResult.Error -> summary
            summary is DataResult.Empty -> summary
            else -> DataResult.Empty(EmptyReason.NoMembers)
        }
    }

    override suspend fun getAgentDirectMessages(priority: DataRequestPriority, agentId: MemberId): DataResult<AgentDmSnapshot> {
        currentContext() ?: return authRequired()
        return executeMember(
            emptyReason = EmptyReason.NoMembers,
            block = { networkClient.agentDirectMessages(priority, agentId) },
            source = "agent_direct_messages",
            mapper = { bodyText ->
                parseSharedAgentDirectMessages(bodyText, agentId)
                    ?: throw IllegalStateException("Agent DM response missing dm array")
            }
        )
    }

    override suspend fun getAgentChannels(priority: DataRequestPriority, agentId: MemberId): DataResult<AgentChannelSnapshot> {
        currentContext() ?: return authRequired()
        return executeMember(
            emptyReason = EmptyReason.NoMembers,
            block = { networkClient.agentChannels(priority, agentId) },
            source = "agent_channels",
            mapper = { bodyText ->
                parseSharedAgentChannels(bodyText, agentId)
                    ?: throw IllegalStateException("Agent channels response missing channel array")
            }
        )
    }

    override suspend fun getAgentReminders(priority: DataRequestPriority, agentId: MemberId): DataResult<AgentReminderSnapshot> =
        getAgentReminders(priority, agentId, includeFired = false)

    override suspend fun getAgentReminders(
        priority: DataRequestPriority,
        agentId: MemberId,
        includeFired: Boolean,
    ): DataResult<AgentReminderSnapshot> {
        currentContext() ?: return authRequired()
        val statusParam = if (includeFired) "scheduled,fired" else "scheduled"
        return executeMember(
            emptyReason = EmptyReason.NoMembers,
            block = { networkClient.reminders(priority, agentId, status = statusParam) },
            source = "agent_reminders",
            mapper = { bodyText ->
                (parseSharedAgentReminders(bodyText, agentId)
                    ?: throw IllegalStateException("Agent reminders response missing reminders"))
                    .copy(includesFired = includeFired)
            }
        )
    }

    override suspend fun getReminderRuns(
        priority: DataRequestPriority,
        reminderId: String,
        before: String?,
        limit: Int,
    ): DataResult<AgentReminderRunsPage> {
        currentContext() ?: return authRequired()
        val cleanId = reminderId.trim()
        if (cleanId.isEmpty()) return DataResult.Empty(EmptyReason.NoMembers)
        return executeMember(
            emptyReason = EmptyReason.NoMembers,
            block = { networkClient.reminderRuns(priority, cleanId, before = before, limit = limit) },
            source = "reminder_runs",
            mapper = { bodyText ->
                parseSharedReminderRunsPage(bodyText)
                    ?: throw IllegalStateException("Reminder runs response missing runs")
            }
        )
    }

    override suspend fun getAgentActivity(
        priority: DataRequestPriority,
        agentId: MemberId
    ): DataResult<AgentActivitySnapshot> = coroutineScope {
        currentContext() ?: return@coroutineScope authRequired()
        val summaryRequest = async { agentsApiClient.agent(agentId) }
        val activityLogRequest = async { getAgentActivityLog(priority, agentId) }
        mergeAgentActivity(
            agentId = agentId,
            logResult = activityLogRequest.await(),
            summary = summaryRequest.await().contentOrNull()
        )
    }

    private suspend fun getAgentActivityLog(
        priority: DataRequestPriority,
        agentId: MemberId
    ): DataResult<AgentActivitySnapshot> {
        currentContext() ?: return authRequired()
        return executeMember(
            emptyReason = EmptyReason.NoMembers,
            // Web loadTrajectoryLog: as many rows as the live log keeps (MAX_TRAJECTORY_ENTRIES).
            block = { networkClient.agentActivityLog(priority, agentId, limit = AgentActivityLogMaxEntries) },
            source = "agent_activity",
            mapper = { bodyText ->
                parseSharedAgentActivity(bodyText, agentId)
                    ?: throw IllegalStateException("Agent activity response missing log array")
            }
        ).also { result ->
            (result as? DataResult.Content)?.data?.let { snapshot ->
                logger(
                    "agent_activity_log_fetch agentId=${agentId.value} mappedCount=${snapshot.activity.size} " +
                        "droppedRows=${snapshot.droppedRowCount}"
                )
                if (snapshot.droppedRowCount > 0) {
                    warningLogger(
                        "projection_value_rejected source=agent_activity field=row agentId=${agentId.value} " +
                            "count=${snapshot.droppedRowCount}"
                    )
                }
            }
        }
    }

    private fun mergeAgentActivity(
        agentId: MemberId,
        logResult: DataResult<AgentActivitySnapshot>,
        summary: AgentSummary?
    ): DataResult<AgentActivitySnapshot> {
        val currentEntry =
            summary?.let {
                currentAgentActivityEntry(
                    agentId = agentId,
                    activity = it.activity,
                    status = it.status,
                    activityDetail = it.activityDetail
                )
            }
        val currentEntries = listOfNotNull(currentEntry)
        return when (logResult) {
            is DataResult.Content -> {
                val activity = mergeAgentActivityEntries(currentEntries + logResult.data.activity)
                logger(
                    "repository_merge domain=agent_activity source=response_merge agentId=${agentId.value} " +
                        "current=${currentEntries.size} log=${logResult.data.activity.size} merged=${activity.size}"
                )
                DataResult.Content(logResult.data.copy(activity = activity))
            }
            is DataResult.Empty -> {
                if (currentEntries.isNotEmpty()) {
                    DataResult.Content(
                        AgentActivitySnapshot(
                            agentId = agentId,
                            activity = mergeAgentActivityEntries(currentEntries)
                        )
                    )
                } else {
                    logResult
                }
            }
            else -> logResult
        }
    }

    override suspend fun getAgentWorkspaces(priority: DataRequestPriority, agentId: MemberId): DataResult<AgentWorkspaceSnapshot> {
        val context = currentContext() ?: return authRequired()
        if (agentId.value.isBlank()) return DataResult.Empty(EmptyReason.NoMembers)
        val lookupResult =
            executeMember(
                emptyReason = EmptyReason.NoMembers,
                block = { networkClient.settingsAgents(priority) },
                source = "agent_workspaces_lookup",
                mapper = { bodyText ->
                    parseSharedAgentWorkspaceLookup(bodyText, agentId)
                        ?: throw IllegalStateException("Agent workspace lookup response missing agent")
                }
            )
        return when (lookupResult) {
            is DataResult.Content -> {
                val lookup = lookupResult.data
                val baseSnapshot =
                    AgentWorkspaceSnapshot(agentId = agentId, computerId = lookup.computerId, computerName = lookup.computerName)
                when {
                    lookup.directWorkspaces.isNotEmpty() -> DataResult.Content(baseSnapshot.copy(workspaces = lookup.directWorkspaces))
                    !lookup.computerId.isNullOrBlank() -> {
                        val machineResult =
                            executeMember(
                                emptyReason = EmptyReason.NoMembers,
                                block = { networkClient.settingsMachineWorkspaces(priority, context.server.id, lookup.computerId) },
                                source = "agent_workspaces_machine",
                                mapper = { bodyText ->
                                    parseSharedSettingsMachineWorkspaces(bodyText)
                                        ?: throw IllegalStateException("Machine workspaces response missing workspace array")
                                }
                            )
                        when (machineResult) {
                            is DataResult.Content -> DataResult.Content(baseSnapshot.copy(workspaces = machineResult.data))
                            is DataResult.Empty, is DataResult.Error, is DataResult.NoPermission ->
                                if (lookup.fallbackWorkspaces.isNotEmpty()) {
                                    DataResult.Content(baseSnapshot.copy(workspaces = lookup.fallbackWorkspaces))
                                } else {
                                    machineResult
                                }
                        }
                    }
                    lookup.fallbackWorkspaces.isNotEmpty() -> DataResult.Content(baseSnapshot.copy(workspaces = lookup.fallbackWorkspaces))
                    else -> DataResult.Empty(EmptyReason.NoMembers)
                }
            }
            is DataResult.Empty -> lookupResult
            is DataResult.Error -> lookupResult
            is DataResult.NoPermission -> lookupResult
        }
    }

    override suspend fun getAgentWorkspaceTree(
        priority: DataRequestPriority,
        agentId: MemberId
    ): DataResult<AgentWorkspaceTreeSnapshot> {
        currentContext() ?: return authRequired()
        if (agentId.value.isBlank()) return DataResult.Empty(EmptyReason.NoMembers)
        return executeMember(
            emptyReason = EmptyReason.NoMembers,
            block = { networkClient.agentWorkspaceFiles(priority, agentId) },
            source = "agent_workspace_root",
            mapper = { bodyText ->
                val children = parseSharedWorkspaceFileNodesOrNull(bodyText)
                    ?: throw IllegalStateException("Workspace file response missing files")
                AgentWorkspaceTreeSnapshot(
                    agentId = agentId,
                    rootPath = "Workspace",
                    root = RaftWorkspaceNode(
                        id = "/",
                        name = "workspace",
                        path = "/",
                        kind = RaftWorkspaceFileKind.Folder,
                        children = children
                    )
                )
            }
        )
    }

    override suspend fun getAgentWorkspaceChildren(
        priority: DataRequestPriority,
        agentId: MemberId,
        dirPath: String
    ): DataResult<AgentWorkspaceChildrenSnapshot> {
        currentContext() ?: return authRequired()
        if (agentId.value.isBlank() || dirPath.isBlank()) return DataResult.Empty(EmptyReason.NoMembers)
        return executeMember(
            emptyReason = EmptyReason.NoMembers,
            block = { networkClient.agentWorkspaceFiles(priority, agentId, dirPath) },
            source = "agent_workspace_children",
            mapper = { bodyText ->
                val children = parseSharedWorkspaceFileNodesOrNull(bodyText)
                    ?: throw IllegalStateException("Workspace file response missing files")
                AgentWorkspaceChildrenSnapshot(agentId = agentId, dirPath = dirPath, children = children)
            }
        )
    }

    override suspend fun readAgentWorkspaceFile(
        priority: DataRequestPriority,
        agentId: MemberId,
        path: String
    ): DataResult<AgentWorkspaceFilePreviewSnapshot> {
        currentContext() ?: return authRequired()
        if (agentId.value.isBlank() || path.isBlank()) return DataResult.Empty(EmptyReason.NoMembers)
        return executeMember(
            emptyReason = EmptyReason.NoMembers,
            block = { networkClient.readAgentWorkspaceFile(priority, agentId, path) },
            source = "agent_workspace_file_read",
            mapper = { bodyText -> parseSharedAgentWorkspaceFilePreviewSnapshot(bodyText, agentId, path) }
        )
    }

    override suspend fun getAgentSkills(priority: DataRequestPriority, agentId: MemberId): DataResult<AgentSkillsSnapshot> {
        currentContext() ?: return authRequired()
        if (agentId.value.isBlank()) return DataResult.Empty(EmptyReason.NoMembers)
        val response =
            try {
                networkClient.agentSkills(priority, agentId)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                return DataResult.Error(ScreenError(code = "network_parse_failed", retryable = true))
            }
        if (response.isMachineOfflineError()) {
            return DataResult.Error(
                ScreenError(
                    code = AGENT_SKILLS_MACHINE_OFFLINE_ERROR_CODE,
                    traceId = response.traceId,
                    retryable = true,
                )
            )
        }
        return executeMember(
            emptyReason = EmptyReason.NoMembers,
            block = { response },
            source = "agent_skills",
            mapper = { bodyText ->
                parseSharedAgentSkillsSnapshot(bodyText, agentId)
                    ?: throw IllegalStateException("Agent skills response missing skill groups")
            }
        )
    }

    override suspend fun getAgentAppLogins(priority: DataRequestPriority, agentId: MemberId): DataResult<AgentAppLoginSnapshot> {
        currentContext() ?: return authRequired()
        if (agentId.value.isBlank()) return DataResult.Empty(EmptyReason.NoMembers)
        return integrationsApiClient.agentIntegrations(agentId).map { it.toSnapshot() }
    }

    override suspend fun revokeAgentAppGrant(priority: DataRequestPriority, grantId: String): AgentAppGrantRevokeOutcome {
        // Signed out: nothing is sent, and the dialog says it didn't revoke.
        currentContext() ?: return AgentAppGrantRevokeOutcome.NotRevoked(AgentAppGrantRevokeFailure.Failed(reason = null, traceId = null))
        return integrationsApiClient.revokeIntegrationGrant(grantId)
    }

    override suspend fun approveAgentAppRequest(priority: DataRequestPriority, requestId: String): DataResult<Unit> {
        currentContext() ?: return authRequired()
        return integrationsApiClient.approveIntegrationRequest(requestId, """{"remember":true}""").map { Unit }
    }

    override suspend fun denyAgentAppRequest(priority: DataRequestPriority, requestId: String): DataResult<Unit> {
        currentContext() ?: return authRequired()
        return integrationsApiClient.denyIntegrationRequest(requestId).map { Unit }
    }

    override suspend fun getAgentGrantableApps(
        priority: DataRequestPriority,
        agentId: MemberId
    ): DataResult<List<AgentGrantableApp>> {
        currentContext() ?: return authRequired()
        if (agentId.value.isBlank()) return DataResult.Content(emptyList())
        return integrationsApiClient.agentGrantableApps(agentId)
    }

    override suspend fun grantAgentAppAccess(
        priority: DataRequestPriority,
        agentId: MemberId,
        clientId: String,
        scopes: List<String>
    ): DataResult<AgentGrantAppResult> {
        currentContext() ?: return authRequired()
        return integrationsApiClient.grantAgentAppAccess(agentId = agentId, clientId = clientId, scopes = scopes)
    }

    override suspend fun getAgentAppEvents(
        priority: DataRequestPriority,
        agentId: MemberId,
        clientId: String?,
        before: String?
    ): DataResult<AgentAppEventPage> {
        currentContext() ?: return authRequired()
        if (agentId.value.isBlank()) return DataResult.Empty(EmptyReason.NoMembers)
        return integrationsApiClient.agentAppEvents(agentId, clientId, before)
    }

    override suspend fun getAgentAppEvent(
        priority: DataRequestPriority,
        agentId: MemberId,
        eventId: String
    ): DataResult<AgentAppEventDetail> {
        currentContext() ?: return authRequired()
        if (agentId.value.isBlank() || eventId.isBlank()) return DataResult.Empty(EmptyReason.NoMembers)
        return integrationsApiClient.agentAppEvent(agentId, eventId)
    }

    override suspend fun startAgent(
        priority: DataRequestPriority,
        agentId: MemberId
    ): DataResult<AgentLifecycleActionResult> {
        val context = currentContext() ?: return authRequired()
        if (agentId.value.isBlank()) return DataResult.Empty(EmptyReason.NoMembers)
        return executeAgentLifecycleAction(agentId, "start") {
            val raw =
                try {
                    agentsApiClient.startAgent(agentId).toLifecycleActionResult(agentId = agentId, action = "start")
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Throwable) {
                    DataResult.Error(ScreenError("agent_start_failed"))
                }
            reconcileAgentStartResult(
                agentId = agentId,
                result = raw,
                liveActivity = resolvedLiveAgentActivity(context.server.id, agentId),
            )
        }
    }

    override suspend fun stopAgent(
        priority: DataRequestPriority,
        agentId: MemberId
    ): DataResult<AgentLifecycleActionResult> {
        currentContext() ?: return authRequired()
        if (agentId.value.isBlank()) return DataResult.Empty(EmptyReason.NoMembers)
        return executeAgentLifecycleAction(agentId, "stop") {
            agentsApiClient.stopAgent(agentId).toLifecycleActionResult(agentId = agentId, action = "stop")
        }
    }

    override suspend fun resetAgent(
        priority: DataRequestPriority,
        request: AgentResetRequest
    ): DataResult<AgentLifecycleActionResult> {
        currentContext() ?: return authRequired()
        if (request.agentId.value.isBlank()) return DataResult.Empty(EmptyReason.NoMembers)
        return executeAgentLifecycleAction(request.agentId, "reset") {
            agentsApiClient.resetAgent(
                request.agentId,
                buildResetAgentBody(request.mode.wireValue)
            ).toLifecycleActionResult(
                agentId = request.agentId,
                action = "reset",
                resetMode = request.mode
            )
        }
    }

    override suspend fun deleteAgent(
        priority: DataRequestPriority,
        agentId: MemberId,
        workspaceChoice: AgentArchiveWorkspaceChoice
    ): DataResult<AgentLifecycleActionResult> {
        currentContext() ?: return authRequired()
        if (agentId.value.isBlank()) return DataResult.Empty(EmptyReason.NoMembers)
        return executeAgentLifecycleAction(agentId, "delete") {
            agentsApiClient.deleteAgent(agentId, workspaceChoice.toRequestBody())
                .toLifecycleActionResult(agentId = agentId, action = "delete")
        }
    }

    override suspend fun assignAgentMachine(
        priority: DataRequestPriority,
        request: AgentMachineAssignmentRequest
    ): DataResult<AgentLifecycleActionResult> {
        currentContext() ?: return authRequired()
        if (request.agentId.value.isBlank()) return DataResult.Empty(EmptyReason.NoMembers)
        val machineId = request.machineId?.trim()?.takeIf { it.isNotBlank() }
        return executeAgentLifecycleAction(request.agentId, "assign_machine") {
            agentsApiClient.assignMachine(
                request.agentId,
                buildAssignAgentMachineBody(machineId)
            ).toLifecycleActionResult(
                agentId = request.agentId,
                action = "assign_machine",
                machineId = machineId
            )
        }
    }

    override suspend fun getChannelMembers(priority: DataRequestPriority, channelId: ChannelId): DataResult<ChannelMemberSnapshot> {
        val context = currentContext() ?: return authRequired()
        val result =
            executeMember(
                emptyReason = EmptyReason.NoMembers,
                block = { networkClient.channelMembers(priority, channelId) },
                source = "channel_members",
                mapper = { bodyText ->
                    parseSharedChannelMemberSnapshot(bodyText, channelId)
                        ?: throw IllegalStateException("Channel members response missing members")
                }
            )
        result.logChannelMemberCounts(source = "channel_members", channelId = channelId.value, logger = logger)
        if (result !is DataResult.Content) return result
        // Member capabilities belong to the channel response, never the roster.
        // Missing/failed detail keeps the readable roster and denies mutations.
        val authorityStore = resolvedChannelAuthorityStore()
        val authorityToken = authorityStore?.captureRequestToken(context.server.id.value)
        val detail = executeMember(
            emptyReason = EmptyReason.NoMembers,
            block = { networkClient.request(priority, "channels/${channelId.value}") },
            source = "channel_member_capabilities",
            mapper = { body ->
                if (authorityStore != null && authorityToken != null) {
                    parseChannelViewerAuthority(body)?.let { (parsedChannelId, authority) ->
                        authorityStore.writeSingleAnswer(authorityToken, parsedChannelId, authority)
                    }
                }
                parseRaftChannelDetail(body)
                    ?: throw IllegalStateException("Channel detail missing")
            },
        )
        val channel = (detail as? DataResult.Content)?.data
            ?.takeIf { it.channelId == channelId }
        val mutable = channel != null && !channel.archived &&
            !(channel.channelType == "channel" && channel.name.removePrefix("#") == "all")
        val members =
            if (mutable) {
                result.data.members
            } else {
                // Archived, #all, or channel-detail-unavailable rosters never allow removal
                // (web ChannelMembers.tsx `!isAllChannel && !isArchived && canRemoveAgent/Human`).
                result.data.members.map { member ->
                    if (member.canRemoveFromChannel == true) member.copy(canRemoveFromChannel = false) else member
                }
            }
        return DataResult.Content(result.data.copy(
            members = members,
            canAddMembers = mutable && channel?.channelCapabilities?.addChannelMembers == true,
            canRemoveMembers = mutable && channel?.channelCapabilities?.removeChannelMembers == true,
            canChangeMemberRoles = mutable && channel?.channelCapabilities?.changeChannelMemberRoles == true,
            federateChannels = if (channel != null && !mutable) false else channel?.channelCapabilities?.federateChannels,
        ))
    }

    override suspend fun addChannelMember(
        priority: DataRequestPriority,
        request: AddChannelMemberRequest
    ): DataResult<ChannelMemberActionResult> {
        currentContext() ?: return authRequired()
        return executeMember(
            emptyReason = EmptyReason.NoMembers,
            block = { networkClient.addChannelMember(priority, request.channelId, request.toBodyText()) },
            source = "channel_member_add",
            mapper = { bodyText ->
                parseSharedChannelMemberActionResult(bodyText, request.channelId, request.memberId, added = true)
                    ?: throw IllegalStateException("Channel member add response missing ok")
            }
        )
    }

    override suspend fun addChannelMembersBatch(
        priority: DataRequestPriority,
        request: AddChannelMembersBatchRequest
    ): DataResult<AddChannelMembersBatchResult> {
        currentContext() ?: return authRequired()
        if (request.userIds.isEmpty() && request.agentIds.isEmpty()) {
            return DataResult.Error(ScreenError(code = "empty_member_batch", retryable = false))
        }
        return executeMember(
            emptyReason = EmptyReason.NoMembers,
            block = { networkClient.addChannelMembersBatch(priority, request.channelId, request.toBodyText()) },
            source = "channel_member_batch_add",
            mapper = { bodyText ->
                parseSharedChannelMembersBatchResult(bodyText)
                    ?: throw IllegalStateException("Channel member batch response missing ok")
            }
        )
    }

    override suspend fun removeChannelMember(
        priority: DataRequestPriority,
        request: RemoveChannelMemberRequest
    ): DataResult<ChannelMemberActionResult> {
        currentContext() ?: return authRequired()
        return executeMember(
            emptyReason = EmptyReason.NoMembers,
            block = { networkClient.removeChannelMember(priority, request.channelId, request.kind, request.memberId) },
            source = "channel_member_remove",
            mapper = { bodyText ->
                parseSharedChannelMemberActionResult(bodyText, request.channelId, request.memberId, added = false)
                    ?: throw IllegalStateException("Channel member remove response missing ok")
            }
        )
    }

    override suspend fun changeChannelMemberRole(
        priority: DataRequestPriority,
        request: ChangeChannelMemberRoleRequest
    ): DataResult<ChannelMemberRoleChangeResult> {
        currentContext() ?: return authRequired()
        if (request.kind != MemberKind.Human && request.kind != MemberKind.Agent) {
            return DataResult.Error(ScreenError(code = "channel_member_role_unsupported_kind", retryable = false))
        }
        return executeMember(
            emptyReason = EmptyReason.NoMembers,
            block = { networkClient.changeChannelMemberRole(priority, request) },
            source = "channel_member_role",
            mapper = { bodyText ->
                parseSharedChannelMemberRoleChangeResult(bodyText, request)
                    ?: throw IllegalStateException("Channel member role response missing changed")
            }
        )
    }

    private suspend fun currentContext(): SharedNetworkServerContext? {
        val session = sessionStore.readSession() ?: return null
        val selectedId = session.currentServerId ?: return null
        return session.toNetworkServerContext(ServerId(selectedId))
    }

    private suspend fun executeAgentLifecycleAction(
        agentId: MemberId,
        action: String,
        block: suspend () -> DataResult<AgentLifecycleActionResult>
    ): DataResult<AgentLifecycleActionResult> {
        val accepted =
            agentLifecycleActionMutex.withLock {
                agentLifecycleActionsInFlight.add(agentId)
            }
        if (!accepted) {
            return DataResult.Error(ScreenError("agent_${action}_in_flight"))
        }
        return try {
            block()
        } finally {
            agentLifecycleActionMutex.withLock {
                agentLifecycleActionsInFlight.remove(agentId)
            }
        }
    }

    private suspend fun getHumanProfile(
        priority: DataRequestPriority,
        memberId: MemberId,
        serverId: ServerId,
        source: String,
        channelId: ChannelId? = null
    ): DataResult<MemberProfile> =
        currentContext()?.let { context ->
            executeMember(
                emptyReason = EmptyReason.NoMembers,
                block = { networkClient.memberProfile(priority, serverId, memberId, channelId) },
                source = source,
                mapper = { bodyText ->
                    parseSharedMemberProfile(bodyText)
                        ?: throw IllegalStateException("Member profile response missing member")
                }
            )
        } ?: authRequired()

    private suspend fun <T> executeMember(
        emptyReason: EmptyReason,
        block: suspend () -> HomeNetworkResponse,
        emptyWhen: (T) -> Boolean = { false },
        source: String? = null,
        mapper: (String) -> T
    ): DataResult<T> {
        var statusCode: Int? = null
        return try {
            val response = block()
            statusCode = response.code
            // A card dialog's add refused 409 CONFIRMATION_VERSION_MISMATCH: the card as it is now (slock #18929).
            if (!response.isSuccessful) return response.toDataError<T>().withActionCardVersionMismatchOf(response)
            val body = response.bodyText.orEmpty()
            if (body.isBlank()) return DataResult.Empty(emptyReason)
            val result =
                parseResponseBodyWithTrace(
                    source = source ?: "member_response",
                    markerPrefix = "members",
                    body = body,
                    code = response.code,
                    hasBody = response.bodyText != null,
                    diagnosticsLogger = if (source != null) logger else ({ _: String -> }),
                    resultLabel = { parsed -> if (emptyWhen(parsed)) "empty" else "content" },
                    parser = { mapper(body) }
                )
            if (emptyWhen(result)) DataResult.Empty(emptyReason) else DataResult.Content(result)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (exception: Exception) {
            if (source != null) {
                warningLogger(
                    "parse_failed source=$source stage=response_or_mapper status=${statusCode ?: "unknown"} exception=${exception::class.simpleName}"
                )
            }
            DataResult.Error(ScreenError(code = "network_parse_failed", retryable = true))
        }
    }
}

private fun <T> DataResult<T>.contentOrNull(): T? =
    (this as? DataResult.Content)?.data

private fun DataResult<AgentAppLoginSnapshot>.toAgentDetailAppLogins(agentId: MemberId): AgentAppLoginSnapshot =
    when (this) {
        is DataResult.Content -> data
        is DataResult.Empty ->
            AgentAppLoginSnapshot(
                agentId = agentId,
                loadState = AgentAppLoginLoadState.Empty
            )
        is DataResult.NoPermission ->
            AgentAppLoginSnapshot(
                agentId = agentId,
                loadState = AgentAppLoginLoadState.NoPermission,
                errorCode = blocker.code,
                permissionBlocker = blocker
            )
        is DataResult.Error ->
            AgentAppLoginSnapshot(
                agentId = agentId,
                loadState = AgentAppLoginLoadState.Error,
                errorCode = error.code,
                screenError = error
            )
    }

fun buildSharedAgentProfileUpdateBody(request: AgentProfileUpdateRequest): String {
    val displayName = request.displayName.trim()
    val description = request.description?.trim()?.takeIf { it.isNotBlank() }
    val body =
        buildJsonObject {
            put("name", displayName)
            put("displayName", displayName)
            if (description == null) {
                put("description", JsonNull)
            } else {
                put("description", description)
            }
            if (request.includeAvatarUrl) {
                val avatarUrl = request.avatarUrl?.trim()?.takeIf { it.isNotBlank() }
                if (avatarUrl == null) {
                    put("avatarUrl", JsonNull)
                } else {
                    put("avatarUrl", avatarUrl)
                }
            }
            if (request.includeServerRole) {
                val role = request.serverRole?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
                if (role == null) {
                    put("serverRole", JsonNull)
                } else {
                    put("serverRole", role)
                }
            }
            if (request.runtimeFormV2 != null) {
                request.runtimeResetMode?.let { put("restartMode", it.wireValue) }
            }
        }
    // Runtime form v2 edit: the server assembles the runtimeConfig from field
    // values, so only the ref and formValues travel (never runtimeConfig).
    return request.runtimeFormV2?.let { body.withRuntimeFormV2(it) }?.toString() ?: body.toString()
}

@Serializable
data class AddAgentChannelMemberRequestBody(val agentId: String)

@Serializable
data class AddUserChannelMemberRequestBody(val userId: String)

private val addChannelMembersBatchBodyJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

private fun AddChannelMembersBatchRequest.toBodyText(): String =
    addChannelMembersBatchBodyJson.encodeToString(
        AddChannelMembersBatchRequestBody(
            userIds = userIds.map { it.value },
            agentIds = agentIds.map { it.value },
            actionCardMessageId = actionCardMessageId?.trim()?.takeIf { it.isNotEmpty() },
            actionCardConfirmationVersion = actionCardConfirmationVersion,
        )
    )

/**
 * Parse the atomic batch-add response. Returns null only when the envelope is
 * malformed (missing `ok`), mirroring [parseSharedChannelMemberActionResult].
 * The server dedupes and is idempotent, so `alreadyMembers`-only is a success.
 */
@RaftCoreInternalApi fun parseSharedChannelMembersBatchResult(bodyText: String): AddChannelMembersBatchResult? {
    val body = runCatching { memberRepositoryJson.decodeFromString<AddChannelMembersBatchResponseBody>(bodyText) }
        .getOrNull()
        ?: return null
    if (!body.ok) return null
    return AddChannelMembersBatchResult(
        addedUserIds = body.added?.userIds.orEmpty(),
        addedAgentIds = body.added?.agentIds.orEmpty(),
        alreadyMemberUserIds = body.alreadyMembers?.userIds.orEmpty(),
        alreadyMemberAgentIds = body.alreadyMembers?.agentIds.orEmpty()
    )
}

@Serializable
private data class AddChannelMembersBatchRequestBody(
    val userIds: List<String>,
    val agentIds: List<String>,
    val actionCardMessageId: String? = null,
    val actionCardConfirmationVersion: Int? = null,
)

@Serializable
private data class AddChannelMembersBatchResponseBody(
    val ok: Boolean = false,
    val added: AddChannelMembersBatchIds? = null,
    val alreadyMembers: AddChannelMembersBatchIds? = null
)

@Serializable
private data class AddChannelMembersBatchIds(
    val userIds: List<String> = emptyList(),
    val agentIds: List<String> = emptyList()
)

/** `PATCH /channels/:id/members/:targetType/:memberId/role` body (slock routes/channels.ts). */
@Serializable
private data class ChangeChannelMemberRoleRequestBody(val role: String)

/**
 * The answer of `PATCH .../role` (slock services/channelService.ts `changeChannelMembershipRole`):
 * `{ changed, channelId, targetType, targetId, channelRole, authorityRevision, eventId }`.
 */
@Serializable
private data class ChangeChannelMemberRoleResponseBody(
    val changed: Boolean,
    val channelRole: String? = null,
)

@RaftCoreInternalApi fun changeChannelMemberRolePath(request: ChangeChannelMemberRoleRequest): String =
    "channels/${request.channelId.value}/members/${request.kind.channelMemberPathSegment}/${request.memberId.value}/role"

@RaftCoreInternalApi fun buildSharedChangeChannelMemberRoleBody(request: ChangeChannelMemberRoleRequest): String =
    memberRepositoryJson.encodeToString(ChangeChannelMemberRoleRequestBody(request.role.wireValue))

@RaftCoreInternalApi fun parseSharedChannelMemberRoleChangeResult(
    bodyText: String,
    request: ChangeChannelMemberRoleRequest,
): ChannelMemberRoleChangeResult? = runCatching {
    val decoded = memberRepositoryJson.decodeFromString(ChangeChannelMemberRoleResponseBody.serializer(), bodyText)
    ChannelMemberRoleChangeResult(
        channelId = request.channelId,
        memberId = request.memberId,
        changed = decoded.changed,
        channelRole = decoded.channelRole?.takeIf { it.isNotBlank() },
    )
}.getOrNull()

private fun AddChannelMemberRequest.toBodyText(): String =
    when (kind) {
        MemberKind.Agent -> memberRepositoryJson.encodeToString(AddAgentChannelMemberRequestBody(memberId.value))
        MemberKind.Human -> memberRepositoryJson.encodeToString(AddUserChannelMemberRequestBody(memberId.value))
        MemberKind.System -> memberRepositoryJson.encodeToString(AddUserChannelMemberRequestBody(memberId.value))
        // Unreachable: external projections can never be added as channel members.
        MemberKind.External -> memberRepositoryJson.encodeToString(AddUserChannelMemberRequestBody(memberId.value))
    }

private data class SharedNetworkServerContext(val session: StoredAuthSession, val server: ServerSummary)

private fun StoredAuthSession.toNetworkServerContext(serverId: ServerId): SharedNetworkServerContext? {
    val requestedId = serverId.value.trim().takeIf { it.isNotBlank() } ?: return null
    val server = servers.firstOrNull { it.id.trim() == requestedId }
        ?.toServerSummary()
        ?.let { summary -> summary.copy(id = ServerId(summary.id.value.trim())) }
        ?: return null
    return SharedNetworkServerContext(session = this, server = server)
}

private fun authRequired(): DataResult.NoPermission =
    authSessionRequiredResult()

private fun guestServerMembersNoPermission(): DataResult.NoPermission =
    DataResult.NoPermission(
        PermissionBlocker(
            code = "server_forbidden",
            requiredCapability = "server_access",
            serverCode = "server_management_guest_forbidden",
            traceId = null,
        )
    )

private fun <T> HomeNetworkResponse.toDataError(): DataResult<T> {
    val envelope = parseHttpErrorEnvelope()
    val serverMessage = envelope?.serverMessage
    val serverCode = envelope?.serverCode
    // botiverse/slock #13604: the agent's Computer lost its access, so its workspace cannot be
    // read; it never comes back by itself, so it is not retryable.
    if (code == 409 && serverCode == ComputerAccessRevokedErrorCode) {
        return DataResult.Error(
            ScreenError(
                code = ComputerAccessRevokedErrorCode,
                retryable = false,
                serverMessage = serverMessage,
                serverCode = serverCode,
                traceId = traceId,
            )
        )
    }
    return when (code) {
        401 -> toAuthSessionRequiredResult(envelope)
        403 ->
            if (isNonPermissionPlanOrQuota403Code(serverCode)) {
                DataResult.Error(
                    ScreenError(
                        code = requireNotNull(serverCode),
                        retryable = false,
                        serverMessage = serverMessage,
                        serverCode = serverCode,
                        traceId = traceId,
                    )
                )
            } else {
                DataResult.NoPermission(
                    PermissionBlocker(
                        code = "server_forbidden",
                        requiredCapability = "server_access",
                        serverMessage = serverMessage,
                        serverCode = serverCode,
                        traceId = traceId,
                    )
                )
            }
        in 500..599 ->
            DataResult.Error(
                ScreenError(
                    code = "server_unavailable",
                    retryable = true,
                    serverMessage = serverMessage,
                    serverCode = serverCode,
                    traceId = traceId,
                )
            )
        else ->
            DataResult.Error(
                ScreenError(
                    code = "http_$code",
                    retryable = code != 404,
                    serverMessage = serverMessage,
                    // The refusal's own code (400 `profile_description_invalid`...), for the editor to name.
                    serverCode = serverCode,
                    formFieldKeys =
                        runtimeFormV2ServerError(errorBodyText?.takeIf { it.isNotBlank() } ?: bodyText)?.fieldKeys.orEmpty(),
                    traceId = traceId,
                )
            )
    }
}

private fun DataResult<AgentCommandResult>.toLifecycleActionResult(
    agentId: MemberId,
    action: String,
    resetMode: AgentResetMode? = null,
    machineId: String? = null
): DataResult<AgentLifecycleActionResult> =
    when (this) {
        is DataResult.Content ->
            DataResult.Content(
                AgentLifecycleActionResult(
                    agentId = agentId,
                    success = data.ok,
                    action = action,
                    resetMode = resetMode,
                    machineId = machineId
                )
            )
        is DataResult.Empty -> DataResult.Empty(reason)
        is DataResult.Error -> DataResult.Error(error)
        is DataResult.NoPermission -> DataResult.NoPermission(blocker)
    }

private fun mergeAgentActivityEntries(incoming: List<AgentActivityEntry>): List<AgentActivityEntry> {
    val merged = LinkedHashMap<String, AgentActivityEntry>()
    for (entry in incoming) {
        merged[entry.activityCacheKey] = entry
    }
    return merged.values.sortedWith(compareBy<AgentActivityEntry> { it.timestamp.orEmpty() }.thenBy { it.id })
}

private val AgentActivityEntry.activityCacheKey: String
    get() = id.ifBlank { listOf(type, timestamp.orEmpty(), body.orEmpty()).joinToString(":") }

private fun String.toMemberComputerBadge(): String = "$MemberComputerBadgePrefix$this"
private fun String.memberComputerLabelOrNull(): String? =
    removePrefix(MemberComputerBadgePrefix).takeIf { startsWith(MemberComputerBadgePrefix) && it.isNotBlank() }
private fun String.memberComputerIdOrNull(): String? =
    removePrefix(MemberComputerIdBadgePrefix).takeIf { startsWith(MemberComputerIdBadgePrefix) && it.isNotBlank() }

private const val MemberComputerBadgePrefix = "computer:"
private const val MemberComputerIdBadgePrefix = "computer-id:"

/**
 * Task #148: names the agents whose list row reaches the members page without a computer id
 * (hashed), so a device run can tell whether the id is lost before or after this merge.
 */
private fun logAgentsWithoutComputer(logger: (String) -> Unit, serverId: ServerId, agents: List<MemberProfile>) {
    val missing = agents.filter { agent ->
        agent.kind == MemberKind.Agent && agent.permissionBadges.none { it.memberComputerIdOrNull() != null }
    }
    logger(
        "repository_agents_computer serverId=${serverId.value} agents=${agents.size} missingComputerId=${missing.size}" +
            missing.joinToString(separator = ",", prefix = " missing=[", postfix = "]") {
                it.id.value.raftAvatarDiagnosticsHash()
            }
    )
}

/** Machine id -> name as the roster's agents already show it (their `computer-id:` + `computer:` badges). */
@RaftCoreInternalApi fun List<MemberProfile>.knownComputerNames(): Map<String, String> =
    buildMap {
        this@knownComputerNames.forEach { member ->
            val machineId = member.permissionBadges.firstNotNullOfOrNull { it.memberComputerIdOrNull() } ?: return@forEach
            val name = member.permissionBadges.firstNotNullOfOrNull { it.memberComputerLabelOrNull() } ?: return@forEach
            put(machineId, name)
        }
    }

@RaftCoreInternalApi fun List<MemberProfile>.resolveComputerLabels(machineNames: Map<String, String>): List<MemberProfile> =
    map { it.resolveComputerLabel(machineNames) }

private fun MemberProfile.resolveComputerLabel(machineNames: Map<String, String>): MemberProfile {
    val currentComputerLabel = permissionBadges.firstNotNullOfOrNull { it.memberComputerLabelOrNull() }
    if (!currentComputerLabel.isNullOrBlank()) return this
    val machineId = permissionBadges.firstNotNullOfOrNull { it.memberComputerIdOrNull() } ?: return this
    val resolvedName = machineNames[machineId]?.takeIf { it.isNotBlank() } ?: return this
    // Task #409: keep the `computer-id:` badge — the members page uses it as
    // the collapse-persistence key, stable across machine renames (same reason
    // web keys agent-machine groups by machineId). Before this fix the badge
    // was stripped on merge and the id never reached the list.
    return copy(permissionBadges = permissionBadges + resolvedName.toMemberComputerBadge())
}

private val MemberProfile.memberKey: String
    get() = "${kind.name}:${id.value}"

private val MemberKind.channelMemberPathSegment: String
    get() =
        when (this) {
            MemberKind.Agent -> "agent"
            MemberKind.Human -> "user"
            MemberKind.System -> "system"
            MemberKind.External -> "external"
        }

private fun DataResult<MemberSnapshot>.logMemberCounts(
    source: String,
    serverId: String,
    logger: (String) -> Unit
) {
    val members = (this as? DataResult.Content)?.data?.members.orEmpty()
    logger(
        "members_count source=$source serverId=$serverId result=${memberResultName()} " +
            "agentsCount=${members.count { it.kind == MemberKind.Agent }} humansCount=${members.count { it.kind == MemberKind.Human }}"
    )
}

private fun DataResult<ChannelMemberSnapshot>.logChannelMemberCounts(
    source: String,
    channelId: String,
    logger: (String) -> Unit
) {
    val members = (this as? DataResult.Content)?.data?.members.orEmpty()
    logger(
        "members_count source=$source channelId=$channelId result=${memberResultName()} " +
            "agentsCount=${members.count { it.kind == MemberKind.Agent }} humansCount=${members.count { it.kind == MemberKind.Human }}"
    )
}

private fun DataResult<*>.memberResultName(): String =
    when (this) {
        is DataResult.Content -> "content"
        is DataResult.Empty -> "empty"
        is DataResult.Error -> "error:${error.code}"
        is DataResult.NoPermission -> "noPermission:${blocker.code}"
    }
