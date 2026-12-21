package com.kieronquinn.app.ambientmusicmod.utils.extensions

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.kieronquinn.app.ambientmusicmod.BuildConfig
import com.kieronquinn.app.ambientmusicmod.ui.activities.MainActivity

private const val INTENT_KEY_SECURITY_TAG = "security_tag"
private const val PENDING_INTENT_REQUEST_CODE = 999

fun Intent.applySecurity(context: Context) {
    val securityTag = PendingIntent.getActivity(
        context,
        PENDING_INTENT_REQUEST_CODE,
        Intent(context, MainActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE
    )
    putExtra(INTENT_KEY_SECURITY_TAG, securityTag)
}

/**
 *  Non-throwing variant of [verifySecurity], safe to use in flow operators where an
 *  unauthorised intent should be filtered out rather than crash the collecting coroutine.
 */
fun Intent.hasValidSecurityTag(): Boolean {
    val securityTag = getParcelableExtra<PendingIntent>(INTENT_KEY_SECURITY_TAG) ?: return false
    return securityTag.creatorPackage == BuildConfig.APPLICATION_ID
}

fun Intent.verifySecurity() {
    if(!hasValidSecurityTag()) throw SecurityException("Unauthorised access")
}