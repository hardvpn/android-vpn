package com.v2ray.ang.extension

import android.content.Intent
import android.os.Build
import android.os.Bundle
import com.v2ray.ang.enums.EConfigType
import java.io.Serializable
import java.net.URI
import kotlin.time.Duration.Companion.milliseconds


val URI.idnHost: String
    get() = host?.replace("[", "")?.replace("]", "").orEmpty()

/**
 * Retrieves a serializable object from the Bundle.
 *
 * @param key The key of the serializable object.
 * @return The serializable object, or null if not found.
 */
inline fun <reified T : Serializable> Bundle.serializable(key: String): T? = when {
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> getSerializable(key, T::class.java)
    else -> @Suppress("DEPRECATION") getSerializable(key) as? T
}

/**
 * Retrieves a serializable object from the Intent.
 *
 * @param key The key of the serializable object.
 * @return The serializable object, or null if not found.
 */
inline fun <reified T : Serializable> Intent.serializable(key: String): T? = when {
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> getSerializableExtra(key, T::class.java)
    else -> @Suppress("DEPRECATION") getSerializableExtra(key) as? T
}

/**
 * Checks if the config type is a complex type (Custom or CustomOutbound).
 *
 * @return True if the config type is Custom or CustomOutbound, false otherwise.
 */
fun EConfigType.isComplexType(): Boolean {
    return this == EConfigType.CUSTOM_OUTBOUND || this == EConfigType.CUSTOM
}

/**
 * Shorthand for delay with Int milliseconds using Duration to avoid legacy Long overload warning.
 */
suspend fun delay(millis: Int) {
    kotlinx.coroutines.delay(millis.toLong().milliseconds)
}

/**
 * Shorthand for delay with Long milliseconds using Duration to avoid legacy Long overload warning.
 */
suspend fun delay(millis: Long) {
    kotlinx.coroutines.delay(millis.milliseconds)
}


