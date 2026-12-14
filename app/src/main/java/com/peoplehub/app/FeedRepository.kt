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

    fun createPost(
        body: String,
        visibility: String = "friends",
        destinationType: String = "profile",
        destinationId: String? = null
    ): JSONObject {
        val payload = JSONObject()
            .put("body", body)
            .put("visibility", visibility)
            .put("destination_type", destinationType)
        if (!destinationId.isNullOrBlank()) payload.put("destination_id", destinationId)
        return ProfileRepository.gateway("post_create", payload)
            .optJSONObject("post")
            ?: throw IllegalStateException("PeopleHub did not return the published post.")
    }

    fun readDestinationFeed(destinationType: String, destinationId: String): List<JSONObject> {
        require(destinationType == "page" || destinationType == "group") { "Invalid destination type." }
        val action = if (destinationType == "page") "page_feed_read" else "group_feed_read"
        val response = ProfileRepository.gateway(action, JSONObject().put("destination_id", destinationId))
        val posts = response.optJSONArray("posts") ?: JSONArray()
        return buildList(posts.length()) {
            for (index in 0 until posts.length()) posts.optJSONObject(index)?.let(::add)
        }
    }

    fun readPost(postId: String): JSONObject {
        return ProfileRepository.gateway("post_read", JSONObject().put("post_id", postId))
            .optJSONObject("post")
            ?: throw IllegalStateException("This post is unavailable or you do not have permission to view it.")
    }

    fun repost(postId: String, caption: String = ""): Boolean {
        val result = ProfileRepository.gateway(
            "post_repost",
            JSONObject().put("post_id", postId).put("caption", caption)
        )
        return result.optBoolean("reposted", false) || result.optBoolean("already_reposted", false)
    }

    fun readComments(postId: String): List<JSONObject> {
        val response = ProfileRepository.gateway("comment_read", JSONObject().put("post_id", postId))
        val comments = response.optJSONArray("comments") ?: JSONArray()
        return buildList(comments.length()) {
            for (index in 0 until comments.length()) comments.optJSONObject(index)?.let(::add)
        }
    }

    fun createComment(postId: String, body: String): JSONObject {
        val payload = JSONObject().put("post_id", postId).put("body", body)
        return ProfileRepository.gateway("comment_create", payload).optJSONObject("comment")
            ?: throw IllegalStateException("PeopleHub did not return the published comment.")
    }

    fun toggleLike(postId: String): JSONObject {
        return ProfileRepository.gateway(
            "reaction_toggle",
            JSONObject().put("post_id", postId).put("reaction", "like")
        )
    }
}
