package app.chennaitwo.api

import kotlinx.serialization.json.Json

/** Lenient on the way in (partly-observed shapes), compact on the way out (no explicit nulls). */
val ApiJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
    coerceInputValues = true
}
