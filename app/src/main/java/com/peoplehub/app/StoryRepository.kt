package com.peoplehub.app

import org.json.JSONArray
import org.json.JSONObject

/** Text Stories API: audience is enforced server-side; each Story expires after 24 hours. */
object StoryRepository {
    fun activeStories(): List<JSONObject> {
        val rows = ProfileRepository.gateway("story_read").optJSONArray("stories") ?: JSONArray()
        return buildList(rows.length()) { for (i in 0 until rows.length()) rows.optJSONObject(i)?.let(::add) }
    }

    fun publish(body: String, visibility: String = "friends"): JSONObject {
        val result = ProfileRepository.gateway("story_create", JSONObject().put("body", body).put("visibility", visibility))
        return result.optJSONObject("story") ?: throw IllegalStateException("PeopleHub did not return your Story.")
    }

    fun archive(storyId: String) {
        ProfileRepository.gateway("story_archive", JSONObject().put("story_id", storyId))
    }

    fun delete(storyId: String) {
        ProfileRepository.gateway("story_delete", JSONObject().put("story_id", storyId))
    }
}
