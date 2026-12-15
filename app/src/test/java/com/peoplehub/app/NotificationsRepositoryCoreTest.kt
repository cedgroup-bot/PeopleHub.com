package com.peoplehub.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
                "[]"
            }
        )
    }

    @Test
    fun loadLatestUsesFirebaseBearerTokenAndScopesQueryToProfile() {
        val harness = Harness()

        val result = harness.repository.loadLatest(25)

        assertEquals(0, result.length())
        val request = harness.requests.single()
        assertEquals("GET", request.method)
        assertTrue(request.path.startsWith("notifications?select="))
        assertTrue(request.path.contains("&user_id=eq.$profileId"))
        assertTrue(request.path.endsWith("&order=created_at.desc&limit=25"))
        assertEquals(token, request.token)
        assertNull(request.body)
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
    fun markReadPatchesOnlyTheSelectedUsersNotification() {
        val harness = Harness()
        val notificationId = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"

        harness.repository.markRead(notificationId)

        val request = harness.requests.single()
        assertEquals("PATCH", request.method)
        assertEquals(
            "notifications?id=eq.$notificationId&user_id=eq.$profileId",
            request.path
        )
        assertEquals(token, request.token)
        assertNotNull(request.body)
        assertTrue(request.body!!.optString("read_at").isNotBlank())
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
    fun markAllReadOnlyTargetsUnreadRowsForCurrentProfile() {
        val harness = Harness()

        harness.repository.markAllRead()

        val request = harness.requests.single()
        assertEquals("PATCH", request.method)
        assertEquals(
            "notifications?user_id=eq.$profileId&read_at=is.null",
            request.path
        )
        assertEquals(token, request.token)
        assertNotNull(request.body)
        assertTrue(request.body!!.optString("read_at").isNotBlank())
    }

    @Test
    fun rejectsMissingProfileBeforeSendingRequest() {
        val repository = NotificationsRepositoryCore(
            profileIdProvider = { "" },
            accessTokenProvider = { token },
            httpExecutor = { _, _, _, _ -> "[]" }
        )

        assertThrows(IllegalArgumentException::class.java) {
            repository.loadLatest()
        }
    }
}
