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
    fun messages(conversationId: String): List<JSONObject> =
        rows(ProfileRepository.gateway("chat_read", JSONObject().put("conversation_id", conversationId)), "messages")
    fun send(conversationId: String, body: String): JSONObject =
        ProfileRepository.gateway("chat_send", JSONObject().put("conversation_id", conversationId).put("body", body))
            .optJSONObject("message") ?: throw IllegalStateException("PeopleHub did not return the sent message.")
}
