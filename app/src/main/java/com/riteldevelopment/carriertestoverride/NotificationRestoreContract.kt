package com.riteldevelopment.carriertestoverride

/** Only the private alias may deliver the one-tap privileged notification action. */
internal object NotificationRestoreContract {
    const val COMPONENT_CLASS =
        "com.riteldevelopment.carriertestoverride.NotificationRestoreActivity"

    fun views(action: String?, componentPackage: String?, componentClass: String?, appPackage: String): Boolean =
        action == MainActivity.ACTION_VIEW_SIM &&
            componentPackage == appPackage && componentClass == COMPONENT_CLASS

    fun accepts(action: String?, componentPackage: String?, componentClass: String?, appPackage: String): Boolean =
        action == MainActivity.ACTION_RESTORE &&
            componentPackage == appPackage && componentClass == COMPONENT_CLASS
}
