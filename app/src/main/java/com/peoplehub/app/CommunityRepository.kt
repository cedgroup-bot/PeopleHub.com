package com.peoplehub.app

import org.json.JSONArray
import org.json.JSONObject

/** Page and Group operations routed through the Firebase-verified Edge Function. */
object CommunityRepository {
    fun createPage(name: String, description: String = ""): JSONObject =
        ProfileRepository.gateway("page_create", JSONObject().put("name", name).put("description", description))
            .optJSONObject("page") ?: throw IllegalStateException("PeopleHub did not return the new Page.")

    fun createGroup(name: String, description: String = "", privacy: String = "public"): JSONObject =
        ProfileRepository.gateway("group_create", JSONObject().put("name", name).put("description", description).put("privacy", privacy))
            .optJSONObject("group") ?: throw IllegalStateException("PeopleHub did not return the new Group.")

    fun myPages(): List<JSONObject> {
        val rows = ProfileRepository.gateway("page_list").optJSONArray("pages") ?: JSONArray()
        return buildList(rows.length()) { for (index in 0 until rows.length()) rows.optJSONObject(index)?.let(::add) }
    }

    fun myGroups(): List<JSONObject> {
        val rows = ProfileRepository.gateway("group_list").optJSONArray("groups") ?: JSONArray()
        return buildList(rows.length()) { for (index in 0 until rows.length()) rows.optJSONObject(index)?.let(::add) }
    }

    fun joinGroup(groupId: String): JSONObject =
        ProfileRepository.gateway("group_join", JSONObject().put("group_id", groupId))
            .optJSONObject("membership") ?: throw IllegalStateException("PeopleHub did not return the Group membership request.")

    fun pendingGroupMembers(groupId: String): List<JSONObject> {
        val rows = ProfileRepository.gateway("group_member_requests", JSONObject().put("group_id", groupId))
            .optJSONArray("requests") ?: JSONArray()
        return buildList(rows.length()) { for (i in 0 until rows.length()) rows.optJSONObject(i)?.let(::add) }
    }

    fun decideGroupMember(groupId: String, memberId: String, decision: String): JSONObject {
        require(decision in setOf("approve", "reject", "ban")) { "Invalid Group membership decision." }
        return ProfileRepository.gateway(
            "group_member_decide",
            JSONObject().put("group_id", groupId).put("member_id", memberId).put("decision", decision)
        )
    }

    fun repostToPage(postId: String, pageId: String, caption: String = ""): Boolean =
        repost(postId, "page", pageId, caption)

    fun repostToGroup(postId: String, groupId: String, caption: String = ""): Boolean =
        repost(postId, "group", groupId, caption)

    private fun repost(postId: String, destinationType: String, destinationId: String, caption: String): Boolean {
        val result = ProfileRepository.gateway("post_repost", JSONObject().put("post_id", postId)
            .put("destination_type", destinationType).put("destination_id", destinationId).put("caption", caption))
        return result.optBoolean("reposted", false) || result.optBoolean("already_reposted", false)
    }
}
