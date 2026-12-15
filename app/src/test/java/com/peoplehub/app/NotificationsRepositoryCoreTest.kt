package com.peoplehub.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationsRepositoryCoreTest {
    private val profileId = "123e4567-e89b-12d3-a456-426614174000"
    private val token = "firebase-test-id-token"

    private data class CapturedRequest(
        val method: String,
        val path: String,
        val token: String,
        val body: org.json.JSONObject?
    )

    private class Harness {
        val requests = mutableListOf<CapturedRequest>()
        val repository = NotificationsRepositoryCore(
            profileIdProvider = { "123e4567-e89b-12d3-a456-426614174000" },
            accessTokenProvider = { "firebase-test-id-token" },
            httpExecutor = { method, path, token, body ->
                requests += CapturedRequest(method, path, token, body)
                """{"notifications":[]}"""
            }
        )
    }

    @Test
    fun loadLatestCallsFirebaseVerifiedFunctionWithLimitAndBearerToken() {
        val harness = Harness()

        val result = harness.repository.loadLatest(25)

        assertEquals(0, result.length())
        val request = harness.requests.single()
        assertEquals("POST", request.method)
        assertEquals("firebase-profile", request.path)
        assertEquals(token, request.token)
        assertNotNull(request.body)
        assertEquals("notifications_read", request.body!!.optString("action"))
        assertEquals(25, request.body!!.optInt("limit"))
    }

    @Test
    fun loadLatestRejectsOutOfRangeLimitBeforeNetworkRequest() {
        val harness = Harness()

        assertThrows(IllegalArgumentException::class.java) {
            harness.repository.loadLatest(101)
        }
        assertTrue(harness.requests.isEmpty())
    }

    @Test
    fun markReadSendsOnlyNotificationIdToFirebaseVerifiedFunction() {
        val harness = Harness()
        val notificationId = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"

        harness.repository.markRead(notificationId)

        val request = harness.requests.single()
        assertEquals("POST", request.method)
        assertEquals("firebase-profile", request.path)
        assertEquals(token, request.token)
        assertNotNull(request.body)
        assertEquals("notification_mark_read", request.body!!.optString("action"))
        assertEquals(notificationId, request.body!!.optString("notification_id"))
        assertEquals(2, request.body!!.length())
    }

    @Test
    fun markReadRejectsMalformedIdWithoutSendingRequest() {
        val harness = Harness()

        assertThrows(IllegalArgumentException::class.java) {
            harness.repository.markRead("not-a-uuid")
        }
        assertTrue(harness.requests.isEmpty())
    }

    @Test
    fun markAllReadUsesDedicatedAuthenticatedAction() {
        val harness = Harness()

        harness.repository.markAllRead()

        val request = harness.requests.single()
        assertEquals("POST", request.method)
        assertEquals("firebase-profile", request.path)
        assertEquals(token, request.token)
        assertNotNull(request.body)
        assertEquals("notifications_mark_all_read", request.body!!.optString("action"))
        assertEquals(1, request.body!!.length())
    }

    @Test
    fun rejectsMissingProfileBeforeSendingRequest() {
        val repository = NotificationsRepositoryCore(
            profileIdProvider = { "" },
            accessTokenProvider = { token },
            httpExecutor = { _, _, _, _ -> """{"notifications":[]}""" }
        )

        assertThrows(IllegalArgumentException::class.java) {
            repository.loadLatest()
        }
    }
}
