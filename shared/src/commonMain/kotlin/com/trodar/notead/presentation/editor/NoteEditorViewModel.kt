package com.trodar.notead.presentation.editor

import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mohamedrejeb.richeditor.model.RichTextState
import com.trodar.domain.model.Note
import com.trodar.domain.repository.NoteadRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds

class NoteEditorViewModel(
    private val savedStateHandle: SavedStateHandle,
    noteId: Long?,
    folderId: Long?,
    private val repository: NoteadRepository
) : ViewModel() {

    private val effectiveNoteId: Long = noteId ?: savedStateHandle.get<Long>("note_id") ?: 0L
    private val effectiveFolderId: Long? = folderId ?: savedStateHandle.get<Long>("folder_id")

    private val _note = MutableStateFlow<Note?>(null)
    val note: StateFlow<Note?> = _note.asStateFlow()

    private val _isModified = MutableStateFlow(false)
    val isModified: StateFlow<Boolean> = _isModified.asStateFlow()

    val richTextState = RichTextState()

    private var lastSavedContent: String = ""
    private var isLoaded: Boolean = false
    private var autoSaveJob: Job? = null
    private var saveJob: Job? = null
    private val saveMutex = Mutex()

    init {
        savedStateHandle["note_id"] = effectiveNoteId
        effectiveFolderId?.let { savedStateHandle["folder_id"] = it }
        loadNote()
        observeTextChangesForAutoSave()
    }

    private fun loadNote() {
        viewModelScope.launch {
            if (effectiveNoteId > 0) {
                val noteWithText = repository.getNoteWithText(effectiveNoteId)
                if (noteWithText != null) {
                    _note.value = noteWithText.note
                    richTextState.setHtml(noteWithText.content)
                }
            } else {
                val now = Clock.System.now().toEpochMilliseconds()
                val newNote = Note(
                    folderId = effectiveFolderId,
                    title = "",
                    createdAt = now,
                    updatedAt = now
                )
                _note.value = newNote
                richTextState.setHtml("")
            }
            lastSavedContent = richTextState.toHtml()
            _isModified.value = false
            isLoaded = true
        }
    }

    private fun observeTextChangesForAutoSave() {
        viewModelScope.launch {
            snapshotFlow {
                richTextState.annotatedString
            }.collect {
                if (!isLoaded) return@collect

                val currentHtml = richTextState.toHtml()
                if (currentHtml != lastSavedContent) {
                    _isModified.value = true
                    autoSaveJob?.cancel()
                    autoSaveJob = viewModelScope.launch {
                        delay(1.seconds)
                        saveNow()
                    }
                } else {
                    autoSaveJob?.cancel()
                    _isModified.value = false
                }
            }
        }
    }

    fun updateNoteBgColor(colorInt: Int) {
        val current = _note.value ?: Note(
            folderId = effectiveFolderId,
            createdAt = Clock.System.now().toEpochMilliseconds(),
            updatedAt = Clock.System.now().toEpochMilliseconds()
        )
        if (current.bgColor != colorInt) {
            _note.value = current.copy(
                bgColor = colorInt,
                updatedAt = Clock.System.now().toEpochMilliseconds()
            )
            saveNow()
        }
    }

    fun saveNow() {
        autoSaveJob?.cancel()
        autoSaveJob = null

        val currentContent = richTextState.toHtml()
        val currentNote = _note.value ?: Note(
            folderId = effectiveFolderId,
            createdAt = Clock.System.now().toEpochMilliseconds(),
            updatedAt = Clock.System.now().toEpochMilliseconds()
        )

        saveJob = viewModelScope.launch {
            saveMutex.withLock {
                withContext(NonCancellable) {
                    if (isTextBlank(currentContent)) {
                        if (currentNote.id > 0) {
                            repository.deleteNote(currentNote.id)
                            _note.value = currentNote.copy(id = 0)
                        }
                        lastSavedContent = currentContent
                        _isModified.value = false
                    } else {
                        val savedId = repository.saveNoteWithContent(currentNote, currentContent)
                        val now = Clock.System.now().toEpochMilliseconds()
                        _note.value = currentNote.copy(
                            id = savedId,
                            title = extractPlainText(currentContent).take(20),
                            createdAt = if (currentNote.id == 0L) now else currentNote.createdAt,
                            updatedAt = now
                        )
                        lastSavedContent = currentContent
                        _isModified.value = false
                    }
                }
            }
        }
    }

    companion object {
        private val HTML_TAG_REGEX = Regex("<[^>]*>")
        private val MULTI_SPACE_REGEX = Regex("\\s+")

        private fun isTextBlank(html: String): Boolean {
            return extractPlainText(html).isBlank()
        }

        private fun extractPlainText(html: String): String {
            return html
                .replace(HTML_TAG_REGEX, "")
                .replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace(MULTI_SPACE_REGEX, " ")
                .trim()
        }
    }
}
