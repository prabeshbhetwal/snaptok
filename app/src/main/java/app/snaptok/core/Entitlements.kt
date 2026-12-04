package app.snaptok.core

/**
 * Internal commercial-readiness boundary.
 * Every feature resolves to [AccessState.Allowed] until paid plan matrices are configured.
 */
enum class AppFeature {
    DIRECT_DOWNLOAD,
    MULTI_PLATFORM_FLOATING,
    PLAYLIST_BATCH,
    PARALLEL_QUEUE,
    ADVANCED_CONTAINERS,
    ENCRYPTED_COOKIES,
    CUSTOM_ENGINE_FLAGS,
}

sealed interface AccessState {
    data object Allowed : AccessState
    data class TrialActive(val daysRemaining: Int) : AccessState
    data class Locked(val feature: AppFeature) : AccessState
}

interface Entitlements {
    fun access(feature: AppFeature): AccessState
    fun isAllowed(feature: AppFeature): Boolean = access(feature) !is AccessState.Locked
}

object FullAccessEntitlements : Entitlements {
    override fun access(feature: AppFeature): AccessState = AccessState.Allowed
}
