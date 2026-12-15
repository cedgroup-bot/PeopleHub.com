package com.peoplehub.app

import org.json.JSONArray
import org.json.JSONObject

/** Direct conversations backed by the Firebase-verified PeopleHub gateway. */
object MessagingRepository {
    private fun rows(response: JSONObject, key: String): List<JSONObject> {
        val array = response.optJSONArray(key) ?: JSONArray()
        return buildList(array.length()) { for (i in 0 until array.length()) array.optJSONObject(i)?.let(::add) }
    }
    fun conversations(): List<JSONObject> = rows(ProfileRepository.gateway("chat_list"), "conversations")
    fun createConversation(profileId: String): JSONObject =
        ProfileRepository.gateway("chat_create", JSONObject().put("profile_id", profileId))
            .optJSONObject("conversation") ?: throw IllegalStateException("PeopleHub did not return the conversation.")
    fun messagePage(
        conversationId: String,
        beforeCreatedAt: String? = null,
        beforeId: String? = null
    ): JSONObject {
        val payload = JSONObject().put("conversation_id", conversationId)
        if (!beforeCreatedAt.isNullOrBlank() || !beforeId.isNullOrBlank()) {
            require(!beforeCreatedAt.isNullOrBlank() && !beforeId.isNullOrBlank()) {
                "Both pagination cursor fields are required."
            }
            payload.put("before_created_at", beforeCreatedAt)
                .put("before_id", beforeId)
        }
        return ProfileRepository.gateway("chat_read", payload)
    }

    fun messages(conversationId: String): List<JSONObject> =
        rows(messagePage(conversationId), "messages")

    fun olderMessages(conversationId: String, cursor: JSONObject): JSONObject {
        val createdAt = cursor.optString("created_at")
        val id = cursor.optString("id")
        require(createdAt.isNotBlank() && id.isNotBlank()) { "A valid message cursor is required." }
        return messagePage(conversationId, createdAt, id)
    }
    fun send(conversationId: String, body: String): JSONObject =
        ProfileRepository.gateway("chat_send", JSONObject().put("conversation_id", conversationId).put("body", body))
            .optJSONObject("message") ?: throw IllegalStateException("PeopleHub did not return the sent message.")
}
