package com.clipvault.app.data.network

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Safe accessors for kotlinx.serialization.json elements that gracefully handle
 * JSON `null` values (JsonNull) or unexpected types without throwing IllegalArgumentException.
 */
internal fun JsonElement?.asObjectOrNull(): JsonObject? = this as? JsonObject

internal fun JsonElement?.asArrayOrEmpty(): List<JsonElement> = (this as? JsonArray).orEmpty()

internal fun JsonElement?.asStringOrNull(): String? =
    (this as? JsonPrimitive)?.takeUnless { it is JsonNull }?.contentOrNull

internal fun JsonElement?.asBooleanOrNull(): Boolean? =
    (this as? JsonPrimitive)?.takeUnless { it is JsonNull }?.booleanOrNull

internal fun JsonElement?.asIntOrNull(): Int? =
    (this as? JsonPrimitive)?.takeUnless { it is JsonNull }?.intOrNull

internal fun JsonElement?.asLongOrNull(): Long? =
    (this as? JsonPrimitive)?.takeUnless { it is JsonNull }?.longOrNull

internal fun JsonElement?.asDoubleOrNull(): Double? =
    (this as? JsonPrimitive)?.takeUnless { it is JsonNull }?.doubleOrNull
