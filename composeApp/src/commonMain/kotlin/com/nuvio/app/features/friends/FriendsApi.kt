package com.nuvio.app.features.friends

import com.nuvio.app.core.network.SupabaseProvider
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.rpc
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put

/** Calls of the WatchParty server for the friends list (server side: friends.py). */
internal object FriendsApi {
    val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        coerceInputValues = true
    }

    suspend fun state(avatarUrl: String?, withAvatar: Boolean): FriendsSnapshot =
        call("friends_state", FriendsSnapshot.serializer()) {
            if (withAvatar) put("p_avatar_url", avatarUrl)
        }

    suspend fun request(username: String): FriendsResult =
        call("friends_request", FriendsResult.serializer()) { put("p_username", username) }

    suspend fun respond(userId: String, accept: Boolean): FriendsResult =
        call("friends_respond", FriendsResult.serializer()) {
            put("p_user_id", userId)
            put("p_accept", accept)
        }

    suspend fun remove(userId: String): FriendsResult =
        call("friends_remove", FriendsResult.serializer()) { put("p_user_id", userId) }

    suspend fun settings(visibility: String?, shareLibrary: Boolean?) {
        call("friends_settings", FriendsMe.serializer()) {
            visibility?.let { put("p_visibility", it) }
            shareLibrary?.let { put("p_share_library", it) }
        }
    }

    suspend fun activity(deviceId: String, media: FriendMedia?, positionMs: Long, durationMs: Long, paused: Boolean) {
        call("friends_activity", FriendsResult.serializer()) {
            put("p_device_id", deviceId)
            media?.let {
                put("p_media", json.encodeToJsonElement(it))
                put("p_position_ms", positionMs)
                put("p_duration_ms", durationMs)
                put("p_paused", paused)
            }
        }
    }

    suspend fun send(userId: String, body: String, clientId: String): FriendSendResult =
        call("friends_send", FriendSendResult.serializer()) {
            put("p_user_id", userId)
            put("p_body", body)
            put("p_client_id", clientId)
        }

    suspend fun messages(userId: String, before: Long?): FriendMessages =
        call("friends_messages", FriendMessages.serializer()) {
            put("p_user_id", userId)
            before?.let { put("p_before", it) }
        }

    suspend fun read(userId: String) {
        call("friends_read", FriendsResult.serializer()) { put("p_user_id", userId) }
    }

    suspend fun recommend(userIds: List<String>, media: FriendMedia, note: String?): FriendsResult =
        call("friends_recommend", FriendsResult.serializer()) {
            putUsers(userIds)
            put("p_media", json.encodeToJsonElement(media))
            note?.let { put("p_note", it) }
        }

    suspend fun dismissRecommendation(metaId: String) {
        call("friends_recommend_dismiss", FriendsResult.serializer()) { put("p_meta_id", metaId) }
    }

    suspend fun sharedList(userId: String): SharedTitles =
        call("friends_shared_list", SharedTitles.serializer()) { put("p_user_id", userId) }

    suspend fun sharedAdd(userIds: List<String>, media: FriendMedia): FriendsResult =
        call("friends_shared_add", FriendsResult.serializer()) {
            putUsers(userIds)
            put("p_media", json.encodeToJsonElement(media))
        }

    suspend fun sharedRemove(userId: String, metaId: String): FriendsResult =
        call("friends_shared_remove", FriendsResult.serializer()) {
            put("p_user_id", userId)
            put("p_meta_id", metaId)
        }

    suspend fun home(): FriendsHome = call("friends_home", FriendsHome.serializer()) {}

    suspend fun askJoin(userId: String): FriendsResult =
        call("friends_ask_join", FriendsResult.serializer()) { put("p_user_id", userId) }

    suspend fun invite(userId: String, partyId: String, answers: String?): FriendsResult =
        call("friends_invite", FriendsResult.serializer()) {
            put("p_user_id", userId)
            put("p_party_id", partyId)
            answers?.let { put("p_answers", it) }
        }

    suspend fun inviteDone(id: String, declined: Boolean) {
        call("friends_invite_done", FriendsResult.serializer()) {
            put("p_id", id)
            put("p_declined", declined)
        }
    }

    suspend fun profile(userId: String): FriendProfile =
        call("friends_profile", FriendProfile.serializer()) { put("p_user_id", userId) }

    private fun JsonObjectBuilder.putUsers(userIds: List<String>) {
        put("p_user_ids", JsonArray(userIds.map(::JsonPrimitive)))
    }

    private suspend fun <T> call(
        function: String,
        serializer: DeserializationStrategy<T>,
        params: JsonObjectBuilder.() -> Unit,
    ): T {
        val body = SupabaseProvider.client.postgrest.rpc(function, buildJsonObject(params)).data
        return json.decodeFromString(serializer, body)
    }
}
