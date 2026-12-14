package com.peoplehub.app

import org.json.JSONArray
import org.json.JSONObject

/** Feed and post operations exposed by the allowlisted Firebase-authenticated gateway. */
object FeedRepository {
    fun readFeed(): List<JSONObject> {
        val response = ProfileRepository.gateway("feed_read")
        val posts = response.optJSONArray("posts") ?: JSONArray()
        return buildList(posts.length()) {
            for (index in 0 until posts.length()) {
                posts.optJSONObject(index)?.let(::add)
            }
        }
    }

    fun createPost(body: String, visibility: String = "friends"): JSONObject {
        val payload = JSONObject()
            .put("body", body)
            .put("visibility", visibility)
        return ProfileRepository.gateway("post_create", payload)
            .optJSONObject("post")
            ?: throw IllegalStateException("PeopleHub did not return the published post.")
    }
}
