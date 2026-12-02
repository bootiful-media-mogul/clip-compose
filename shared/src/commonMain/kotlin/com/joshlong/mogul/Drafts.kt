package com.joshlong.mogul

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Where the clip screen keeps what's typed into it until it's saved, by page. The browser
 * extension's popup closes the moment it loses focus, taking anything typed with it; the
 * apps' screens live on in the background, so they keep [None].
 */
interface Drafts {

    suspend fun load(key: String): String?

    suspend fun save(key: String, value: String)

    suspend fun clear(key: String)

    object None : Drafts {
        override suspend fun load(key: String): String? = null
        override suspend fun save(key: String, value: String) = Unit
        override suspend fun clear(key: String) = Unit
    }
}

// what's typed into the form, and what the note goes on
internal data class Draft(val title: String, val url: String, val note: String, val attach: Attach)

internal fun draftKey(page: Page) = "draft:" + page.url

internal fun Draft.encode(): String = buildJsonObject {
    put("title", JsonPrimitive(title))
    put("url", JsonPrimitive(url))
    put("note", JsonPrimitive(note))
    put("kind", JsonPrimitive(attach.kind.name))
    put("picks", buildJsonObject {
        for ((kind, pick) in attach.picks)
            put(kind.name, buildJsonObject {
                put("parentId", pick.parentId?.let(::JsonPrimitive) ?: JsonNull)
                put("childId", pick.childId?.let(::JsonPrimitive) ?: JsonNull)
                put("wholeParent", JsonPrimitive(pick.wholeParent))
            })
    })
}.toString()

// a draft that can't be read (an older popup's, say) is no draft
internal fun decodeDraft(value: String?): Draft? = value?.let {
    runCatching {
        val json = Json.parseToJsonElement(it).jsonObject
        fun JsonObject.text(name: String) = this[name]?.jsonPrimitive?.contentOrNull.orEmpty()
        val picks = json["picks"]?.jsonObject.orEmpty().mapNotNull { (kind, pick) ->
            val p = pick.jsonObject
            val k = AttachKind.entries.firstOrNull { it.name == kind } ?: return@mapNotNull null
            k to Pick(
                parentId = (p["parentId"] as? JsonPrimitive)?.intOrNull,
                childId = (p["childId"] as? JsonPrimitive)?.intOrNull,
                wholeParent = (p["wholeParent"] as? JsonPrimitive)?.booleanOrNull ?: false,
            )
        }.toMap()
        val kind = AttachKind.entries.firstOrNull { k -> k.name == json.text("kind") } ?: AttachKind.GLOBAL
        Draft(json.text("title"), json.text("url"), json.text("note"), Attach(kind, Attach().picks + picks))
    }.getOrNull()
}
