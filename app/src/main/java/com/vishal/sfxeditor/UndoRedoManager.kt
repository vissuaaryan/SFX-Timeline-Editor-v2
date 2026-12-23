package com.vishal.sfxeditor

/**
 * 30-step immutable Undo/Redo stack for every project session.
 * Captures project mix settings, asset links, and all timeline cue edits.
 */
data class EditorSnapshot(
    val project: SfxProject,
    val assets: List<AssetSlot>,
    val events: List<AudioEvent>
)

class UndoRedoManager(private val maxSteps: Int = 30) {
    private val undoStack = ArrayDeque<EditorSnapshot>()
    private val redoStack = ArrayDeque<EditorSnapshot>()

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()
    val undoCount: Int get() = undoStack.size
    val redoCount: Int get() = redoStack.size

    fun recordBeforeChange(current: EditorSnapshot) {
        if (undoStack.lastOrNull() == current) return
        undoStack.addLast(current)
        if (undoStack.size > maxSteps) {
            undoStack.removeFirst()
        }
        redoStack.clear()
    }

    fun undo(current: EditorSnapshot): EditorSnapshot? {
        if (undoStack.isEmpty()) return null
        val previous = undoStack.removeLast()
        redoStack.addLast(current)
        if (redoStack.size > maxSteps) {
            redoStack.removeFirst()
        }
        return previous
    }

    fun redo(current: EditorSnapshot): EditorSnapshot? {
        if (redoStack.isEmpty()) return null
        val next = redoStack.removeLast()
        undoStack.addLast(current)
        if (undoStack.size > maxSteps) {
            undoStack.removeFirst()
        }
        return next
    }

    fun clear() {
        undoStack.clear()
        redoStack.clear()
    }
}
