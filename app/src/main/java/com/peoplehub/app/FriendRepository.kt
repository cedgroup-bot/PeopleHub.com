package com.peoplehub.app

import org.json.JSONArray
import org.json.JSONObject

/** Friend discovery and relationship operations through the verified Firebase gateway. */
object FriendRepository {
    private fun rows(response: JSONObject, key: String): List<JSONObject> {
        val array = response.optJSONArray(key) ?: JSONArray()
        return buildList(array.length()) { for (i in 0 until array.length()) array.optJSONObject(i)?.let(::add) }
    }
    fun search(query: String): List<JSONObject> = rows(ProfileRepository.gateway("friend_search", JSONObject().put("query", query)), "people")
    fun friends(): List<JSONObject> = rows(ProfileRepository.gateway("friend_list"), "friends")
    fun incomingRequests(): List<JSONObject> = rows(ProfileRepository.gateway("friend_requests"), "requests")
    fun sendRequest(profileId: String) { ProfileRepository.gateway("friend_request", JSONObject().put("profile_id", profileId)) }
    fun accept(requestId: String) { ProfileRepository.gateway("friend_accept", JSONObject().put("request_id", requestId)) }
    fun remove(friendshipId: String) { ProfileRepository.gateway("friend_remove", JSONObject().put("friendship_id", friendshipId)) }
}
