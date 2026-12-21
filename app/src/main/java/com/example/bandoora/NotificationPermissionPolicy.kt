package com.example.bandoora

internal object NotificationPermissionPolicy {
    enum class AccountAction { REQUEST_PERMISSION, OPEN_APP_SETTINGS, NO_ACTION }

    fun shouldRequestOnFirstHome(
        role: String?,
        adminPreview: Boolean,
        permissionGranted: Boolean,
        alreadyAttempted: Boolean
    ): Boolean = (role == null || role == "USER") && !adminPreview &&
        !permissionGranted && !alreadyAttempted

    fun accountAction(
        permissionGranted: Boolean,
        alreadyAttempted: Boolean,
        shouldShowRationale: Boolean
    ): AccountAction = when {
        permissionGranted -> AccountAction.NO_ACTION
        !alreadyAttempted || shouldShowRationale -> AccountAction.REQUEST_PERMISSION
        else -> AccountAction.OPEN_APP_SETTINGS
    }
}
