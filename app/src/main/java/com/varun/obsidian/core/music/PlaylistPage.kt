package com.varun.obsidian.core.music

import org.json.JSONArray
import org.json.JSONObject

/** A missing continuation payload is a failed page, never evidence of playlist exhaustion. */
internal data class PlaylistPage(val items: JSONArray, val next: String?) {
    companion object {
        fun fromShelf(shelf: JSONObject): PlaylistPage? {
            val items = shelf.optJSONArray("contents") ?: return null
            val legacy = shelf.optJSONArray("continuations")?.optJSONObject(0)
                ?.optJSONObject("nextContinuationData")?.optString("continuation")?.takeIf { it.isNotBlank() }
            return PlaylistPage(items, nextToken(items) ?: legacy)
        }

        fun nextToken(items: JSONArray): String? {
            for (i in 0 until items.length()) {
                val marker = items.optJSONObject(i)?.optJSONObject("continuationItemRenderer") ?: continue
                val command = marker.optJSONObject("continuationEndpoint")
                    ?: marker.optJSONObject("button")?.optJSONObject("buttonRenderer")?.optJSONObject("command")
                return requireNotNull(command?.optJSONObject("continuationCommand")?.optString("token")
                    ?.takeIf { it.isNotBlank() }) { "Invalid playlist continuation" }
            }
            return null
        }

        fun continuation(root: JSONObject): PlaylistPage? {
            for (key in listOf("onResponseReceivedActions", "onResponseReceivedEndpoints", "onResponseReceivedCommands")) {
                val actions = root.optJSONArray(key) ?: continue
                for (i in 0 until actions.length()) {
                    val action = actions.optJSONObject(i) ?: continue
                    val append = action.optJSONObject("appendContinuationItemsAction") ?: continue
                    val items = append.optJSONArray("continuationItems") ?: continue
                    if (items.length() > 0) return PlaylistPage(items, nextToken(items))
                }
            }
            val contents = root.optJSONObject("continuationContents") ?: return null
            for (key in listOf("musicPlaylistShelfContinuation", "playlistVideoListContinuation", "musicShelfContinuation")) {
                val page = contents.optJSONObject(key)?.let { fromShelf(it) } ?: continue
                if (page.items.length() > 0) return page
            }
            return null
        }
    }
}
