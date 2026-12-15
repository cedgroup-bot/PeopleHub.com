package com.peoplehub.app

/** Validates identifiers accepted by notification mutation endpoints. */
internal object NotificationInputValidator {
    private val uuidPattern = Regex(
        "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$"
    )

    fun requireValidNotificationId(notificationId: String) {
        require(uuidPattern.matches(notificationId)) {
            "A valid notification ID is required."
        }
    }
}
