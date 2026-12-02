@file:OptIn(ExperimentalWasmJsInterop::class)

package com.joshlong.mogul.extension

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.window.ComposeViewport
import com.joshlong.mogul.App
import com.joshlong.mogul.Drafts
import com.joshlong.mogul.Page
import com.joshlong.mogul.sessionMogulClient
import io.ktor.client.engine.js.JsClientEngineConfig
import kotlinx.coroutines.await
import kotlin.js.Promise

// what bootstrap.js gathered from chrome before the screen started, in globalThis.mogulClip
private fun server(): String = js("globalThis.mogulClip.server")

private fun title(): String = js("globalThis.mogulClip.title")

private fun url(): String = js("globalThis.mogulClip.url")

private fun selection(): String = js("globalThis.mogulClip.selection")

private fun loadDraft(key: String): Promise<JsString?> = js("globalThis.mogulClip.loadDraft(key)")

private fun saveDraft(key: String, value: String): Promise<JsAny?> = js("globalThis.mogulClip.saveDraft(key, value)")

private fun clearDraft(key: String): Promise<JsAny?> = js("globalThis.mogulClip.clearDraft(key)")

private fun openStudio(): Unit = js("globalThis.mogulClip.openStudio()")

private fun closePopup(): Unit = js("window.close()")

private fun includeCredentials(): JsString = "include".toJsString()

// chrome.storage.session: gone when the browser closes, which is long enough for a draft
private object SessionDrafts : Drafts {
    override suspend fun load(key: String): String? = loadDraft(key).await<JsString?>()?.toString()
    override suspend fun save(key: String, value: String) {
        saveDraft(key, value).await<JsAny?>()
    }

    override suspend fun clear(key: String) {
        clearDraft(key).await<JsAny?>()
    }
}

// the only page the popup opens is the studio: in a new tab, closing the popup
private object StudioTab : UriHandler {
    override fun openUri(uri: String) = openStudio()
}

@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    // the gateway's session cookie rides along on every request, as it does for the studio:
    // being signed in to the studio in this browser is all it takes
    val client = sessionMogulClient(server()) {
        engine {
            (this as JsClientEngineConfig).configureRequest { credentials = includeCredentials() }
        }
    }
    val page = Page(title = title(), url = url(), selection = selection())
    ComposeViewport {
        CompositionLocalProvider(LocalUriHandler provides StudioTab) {
            App(page = page, client = client, onFinished = ::closePopup, drafts = SessionDrafts)
        }
    }
}
