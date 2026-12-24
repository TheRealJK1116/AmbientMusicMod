package com.kieronquinn.app.ambientmusicmod.components.nowplaying

import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import com.kieronquinn.app.ambientmusicmod.utils.extensions.getPackageInfoCompat
import java.security.MessageDigest

/**
 * SHA-256 fingerprints of APK signing certificates, used to answer "is this the same
 * Now Playing that AMM installed?" without ever needing a private key.
 *
 * Everything here is deliberately free of Android types in its core so it can be unit tested;
 * the Android-facing helpers sit at the bottom.
 */

private const val FINGERPRINT_ALGORITHM = "SHA-256"

/** Formats [bytes] as the conventional uppercase, colon-separated hex fingerprint. */
fun formatFingerprint(bytes: ByteArray): String {
    return bytes.joinToString(":") { byte ->
        String.format("%02X", byte)
    }
}

/** Computes the SHA-256 fingerprint of arbitrary certificate bytes. */
fun fingerprintOf(bytes: ByteArray): String {
    val digest = MessageDigest.getInstance(FINGERPRINT_ALGORITHM)
    return formatFingerprint(digest.digest(bytes))
}

/**
 * Case-insensitive comparison that tolerates the two common renderings of a fingerprint:
 * colon-separated (`AB:CD:...`) and bare hex (`ABCD...`).
 */
fun fingerprintsMatch(expected: String?, actual: String?): Boolean {
    if (expected.isNullOrBlank() || actual.isNullOrBlank()) return false
    return normaliseFingerprint(expected) == normaliseFingerprint(actual)
}

internal fun normaliseFingerprint(value: String): String {
    return value.trim().replace(":", "").replace(" ", "").uppercase()
}

/** Convenience for [Signature], which is what PackageManager hands back. */
fun Signature.toFingerprint(): String = fingerprintOf(toByteArray())

/**
 * Reads the signer certificate fingerprint of an installed package.
 *
 * Returns null when the package is missing or its signature cannot be read - callers treat
 * that as "unknown" rather than "mismatch" so a transient read failure never locks the user
 * out of their own device.
 */
fun PackageManager.getSignerFingerprint(packageName: String): String? {
    return try {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }
        val info = getPackageInfoCompat(packageName, flags)
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners
        } else {
            @Suppress("DEPRECATION")
            info.signatures
        }
        signatures?.firstOrNull()?.toFingerprint()
    } catch (e: Exception) {
        null
    }
}
