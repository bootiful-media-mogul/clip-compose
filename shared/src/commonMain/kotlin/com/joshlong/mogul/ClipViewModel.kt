package com.joshlong.mogul

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class Screen { LOADING, SIGNED_OUT, FORM, SAVED, NONE }

// the attach-to dropdowns, as drawn for the chosen kind
data class AttachChoices(
    val parents: List<Notable> = emptyList(),
    val children: List<Notable>? = null, // null until a parent is picked
    // the newest [PAGE] of a parent's children, or the best [PAGE] a search finds. if
    // the page came back full there may be more, so the dropdown searches mogul, not the page
    val more: Boolean = false,
    // the picked child, which may be older than anything on the page
    val picked: Notable? = null,
)

// how many episodes or posts the dropdowns show at once: a blog can have thousands
internal const val PAGE = 100

// how long typing has to pause before a search goes to mogul, in milliseconds
private const val SEARCH_PAUSE = 300L

data class ClipState(
    val screen: Screen = Screen.LOADING,
    val mogul: Mogul? = null,
    val notes: List<Note> = emptyList(), // this page's notes, wherever they're attached, newest first
    val title: String = "",
    val url: String = "",
    val note: String = "",
    val attach: Attach = Attach(),
    val choices: AttachChoices = AttachChoices(),
    val saving: Boolean = false,
    val savedMessage: String = "",
    val error: String? = null,
) {
    // a page has at most one note on each thing it's noted on: this is the one on what's
    // picked now, if there is one. saving updates it; otherwise saving makes a new note
    val existing: Note?
        get() {
            val mogul = this.mogul ?: return null
            val target = attachTarget(this.attach, mogul) as? Target.To ?: return null
            return this.notes.firstOrNull { it.type == target.type && it.notableId == target.id }
        }

    val panelTitle: String get() = if (this.existing != null) "Your note on this page" else "Clip this page"

    val saveLabel: String
        get() = when {
            this.saving -> "Saving…"
            this.existing != null -> "Update note"
            else -> "Save note"
        }
}

// the clip popup: saves a page to Mogul as a note on the signed-in mogul
class ClipViewModel(
    private val client: MogulClient,
    private val page: Page,
    private val drafts: Drafts = Drafts.None,
) : ViewModel() {

    private val state = MutableStateFlow(ClipState())

    val ui: StateFlow<ClipState> = this.state.asStateFlow()

    private val lists = mutableMapOf<String, List<Notable>>() // the podcasts, episodes, blogs, and posts loaded so far

    private var attaching: Job? = null

    private var searching: Job? = null

    init {
        connect()
    }

    fun connect() {
        this.state.value = ClipState()
        this.viewModelScope.launch {
            guarded {
                val mogul = client.me()
                state.update { it.copy(mogul = mogul) }
                fillForm()
            }
        }
    }

    // signing in opens the system browser on auth0; closing it without signing in leaves
    // the sign-in screen up, and anything else that goes wrong shows as an error
    fun signIn(openStudio: () -> Unit) {
        this.state.update { it.copy(error = null) }
        this.viewModelScope.launch {
            guarded {
                if (client.signIn()) connect() else openStudio()
            }
        }
    }

    fun title(value: String) = this.edit { it.copy(title = value) }

    fun url(value: String) = this.edit { it.copy(url = value) }

    fun note(value: String) = this.edit { it.copy(note = value) }

    private fun edit(change: (ClipState) -> ClipState) {
        this.state.update(change)
        this.keepDraft()
    }

    // what's in the form, kept until it's saved, in case the screen goes away first
    private fun keepDraft() {
        val s = this.state.value
        if (s.screen != Screen.FORM)
            return
        val draft = Draft(s.title, s.url, s.note, s.attach).encode()
        this.viewModelScope.launch { drafts.save(draftKey(page), draft) }
    }

    // the popup starts afresh every time it opens; the app's screen lives on in the
    // background, so the podcasts, blogs, episodes, and posts it loaded may be out of date
    // by the time it's back. load them again, keeping what's been picked
    fun refresh() {
        this.lists.clear()
        if (this.state.value.screen == Screen.FORM)
            this.showAttachment()
    }

    fun attachKind(kind: AttachKind) {
        this.retarget { it.copy(error = null, attach = it.attach.copy(kind = kind)) }
        this.keepDraft()
        this.showAttachment()
    }

    fun attachParent(id: Int?) {
        this.retarget { it.copy(error = null, attach = it.attach.withPick(Pick(parentId = id))) }
        this.keepDraft()
        this.showAttachment()
    }

    // null is "the whole podcast"
    fun attachChild(id: Int?) {
        this.retarget {
            it.copy(
                error = null,
                attach = it.attach.withPick(it.attach.pick.copy(childId = id, wholeParent = id == null)),
                choices = it.choices.copy(picked = it.choices.children?.firstOrNull { child -> child.id == id }),
            )
        }
        this.keepDraft()
    }

    // the episodes or posts mogul's search finds for what's been typed into the dropdown,
    // best first, once typing pauses. a blank search goes back to the newest
    fun searchChildren(query: String) {
        this.searching?.cancel()
        val spec = AttachSpec.of(this.state.value.attach.kind) ?: return
        val parentId = this.state.value.attach.pick.parentId ?: return
        this.searching = this.viewModelScope.launch {
            guarded {
                val children = if (query.isBlank()) newest(spec, parentId) else {
                    delay(SEARCH_PAUSE)
                    when (spec) {
                        AttachSpec.PODCASTS -> client.searchEpisodes(parentId, query)
                        AttachSpec.BLOGS -> client.searchPosts(parentId, query)
                    }.take(PAGE)
                }
                state.update { it.copy(choices = it.choices.copy(children = children)) }
            }
        }
    }

    // changes what the note goes on. a page has one note per thing it's noted on, so moving
    // to something that already has this page's note opens that note. moving to something
    // that doesn't keeps what's in the form: saving makes a new note there, and leaves the
    // note that was open where it was
    private fun retarget(change: (ClipState) -> ClipState) = this.state.update { before ->
        val after = change(before)
        val existing = after.existing
        if (existing == null || existing.id == before.existing?.id) after
        else after.withNote(existing)
    }

    private fun ClipState.withNote(note: Note) = this.copy(
        title = note.title.orEmpty(),
        url = note.url.orEmpty(),
        note = appendSelection(note.note.orEmpty(), page.selection),
    )

    // a draft left from before picks up where it left off. otherwise, if this page was
    // clipped before, reopen its newest note, on whatever that's attached to
    private suspend fun fillForm() {
        val notes = if (isWebUrl(this.page.url)) this.client.notesForUrl(this.page.url) else emptyList()
        val newest = notes.firstOrNull()
        val draft = decodeDraft(this.drafts.load(draftKey(this.page)))
        val attach = draft?.attach ?: if (newest != null) this.attachmentOf(newest) else Attach()
        this.state.update {
            if (draft != null) it.copy(notes = notes, attach = attach, screen = Screen.FORM, title = draft.title, url = draft.url, note = draft.note)
            else if (newest != null) it.copy(notes = notes, attach = attach, screen = Screen.FORM).withNote(newest)
            else it.copy(
                title = this.page.title,
                url = if (isWebUrl(this.page.url)) this.page.url else "",
                note = this.page.selection,
                screen = Screen.FORM,
            )
        }
        this.showAttachment()
    }

    // where an existing note is attached, in the screen's terms
    private suspend fun attachmentOf(note: Note): Attach {
        val id = note.notableId
        return when (note.type) {
            "episode" -> Attach(AttachKind.PODCASTS).withPick(Pick(this.client.podcastOfEpisode(id), id))
            "podcast" -> Attach(AttachKind.PODCASTS).withPick(Pick(id, wholeParent = true))
            "post" -> Attach(AttachKind.BLOGS).withPick(Pick(this.client.blogOfPost(id), id))
            else -> Attach()
        }
    }

    private suspend fun cached(key: String, load: suspend () -> List<Notable>): List<Notable> =
        this.lists[key] ?: load().also { this.lists[key] = it }

    private suspend fun newest(spec: AttachSpec, parentId: Int): List<Notable> = when (spec) {
        AttachSpec.PODCASTS -> cached("podcasts:$parentId") { client.podcastEpisodes(parentId, first = PAGE) }
        AttachSpec.BLOGS -> cached("blogs:$parentId") { client.blogPosts(parentId, first = PAGE) }
    }.newestFirst()

    // loads what the attach-to dropdowns list for the chosen kind
    private fun showAttachment() {
        this.attaching?.cancel()
        this.searching?.cancel()
        this.state.update { it.copy(choices = AttachChoices()) }
        val spec = AttachSpec.of(this.state.value.attach.kind) ?: return
        this.attaching = this.viewModelScope.launch {
            guarded {
                val parents = when (spec) {
                    AttachSpec.PODCASTS -> cached("podcasts") { client.podcasts() }
                    AttachSpec.BLOGS -> cached("blogs") { client.blogs() }
                }
                // with only one podcast or blog, there's nothing to choose
                var pick = state.value.attach.pick
                if (pick.parentId == null && parents.size == 1) {
                    pick = pick.copy(parentId = parents.single().id)
                    retarget { it.copy(attach = it.attach.withPick(pick)) }
                }
                state.update { it.copy(choices = AttachChoices(parents)) }
                val parentId = pick.parentId ?: return@guarded
                val children = newest(spec, parentId)
                // a note on an old post: the post's not on the page, but it's still the one picked
                val picked = pick.childId?.let { id ->
                    children.firstOrNull { it.id == id } ?: when (spec) {
                        AttachSpec.PODCASTS -> client.podcastEpisode(id)
                        AttachSpec.BLOGS -> client.blogPost(id)
                    }
                }
                state.update { it.copy(choices = AttachChoices(parents, children, more = children.size >= PAGE, picked = picked)) }
            }
        }
    }

    fun save() {
        val s = this.state.value
        val mogul = s.mogul ?: return
        if (s.saving)
            return
        val title = s.title.trim()
        val url = s.url.trim()
        val error = when {
            url.isNotEmpty() && !isWebUrl(url) -> "The URL has to start with http:// or https://."
            title.isEmpty() && url.isEmpty() && s.note.isBlank() -> "There is nothing to save yet."
            else -> null
        }
        val target = attachTarget(s.attach, mogul)
        if (error != null || target is Target.Invalid) {
            this.state.update { it.copy(error = error ?: (target as Target.Invalid).message) }
            return
        }
        target as Target.To
        this.state.update { it.copy(error = null, saving = true) }
        this.viewModelScope.launch {
            guarded {
                val existing = s.existing
                val saved = if (existing != null)
                    client.updateNote(existing.id, title.ifEmpty { null }, url.ifEmpty { null }, s.note, target.type, target.id)
                else
                    client.createNote(target.type, target.id, title.ifEmpty { null }, url.ifEmpty { null }, s.note)
                if (!saved)
                    throw IllegalStateException("Mogul did not save the note.")
                drafts.clear(draftKey(page))
                state.update {
                    it.copy(screen = Screen.SAVED, savedMessage = if (existing != null) "Updated your note." else "Saved to your notes.")
                }
            }
            state.update { it.copy(saving = false) }
        }
    }

    // a signed-out answer shows the sign-in screen; anything else shows as an error
    private suspend fun guarded(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: SignedOutException) {
            this.state.update { it.copy(screen = Screen.SIGNED_OUT) }
        } catch (e: Exception) {
            this.state.update {
                it.copy(
                    screen = if (it.screen == Screen.LOADING) Screen.NONE else it.screen,
                    error = e.message ?: e.toString(),
                )
            }
        }
    }
}
