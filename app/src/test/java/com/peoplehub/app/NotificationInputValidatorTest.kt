package com.peoplehub.app

import org.junit.Assert.assertThrows
import org.junit.Test

class NotificationInputValidatorTest {
    @Test
    fun acceptsUuidShapedNotificationId() {
        NotificationInputValidator.requireValidNotificationId("123e4567-e89b-12d3-a456-426614174000")
    }

    @Test
    fun rejectsBlankNotificationId() {
        assertThrows(IllegalArgumentException::class.java) {
            NotificationInputValidator.requireValidNotificationId("")
        }
    }

    @Test
    fun rejectsShortNotificationId() {
        assertThrows(IllegalArgumentException::class.java) {
            NotificationInputValidator.requireValidNotificationId("1234")
        }
    }

    @Test
    fun rejectsNonUuidCharacters() {
        assertThrows(IllegalArgumentException::class.java) {
            NotificationInputValidator.requireValidNotificationId("123e4567-e89b-12d3-a456-42661417400z")
        }
    }
}
