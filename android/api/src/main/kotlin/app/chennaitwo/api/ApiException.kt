package app.chennaitwo.api

/** A non-2xx reply. [errorCode] is the backend's, e.g. INVALID_TOKEN or VEHICLE_SERVICE_TIER_UNSERVICEABLE. */
class ApiException(
    val status: Int,
    val errorCode: String?,
    message: String,
    /** From a `Retry-After` header (seconds), when the backend sent one. */
    val retryAfterSeconds: Long? = null,
) : Exception(message) {
    val isInvalidToken: Boolean get() = errorCode == "INVALID_TOKEN" || status == 401
    val isTierUnserviceable: Boolean get() = errorCode == "VEHICLE_SERVICE_TIER_UNSERVICEABLE"
    val isRateLimited: Boolean get() = status == 429
}
