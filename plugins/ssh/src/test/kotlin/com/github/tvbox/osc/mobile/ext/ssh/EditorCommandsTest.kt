package com.github.tvbox.osc.mobile.ext.ssh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorCommandsTest {
    private fun String.apply(edit: EditorEdit) = replaceRange(edit.start, edit.start + edit.removed.length, edit.inserted)

    @Test fun forwardAndBackwardSearchWrapAcrossUnicodeText() {
        val text = "雪\n😀雪"
        val first = EditorSelection(0, 1)
        val second = EditorSelection(4, 5)
        assertEquals(second, findEditorMatch(text, "雪", first))
        assertEquals(first, findEditorMatch(text, "雪", second))
        assertEquals(second, findEditorMatch(text, "雪", first, previous = true))
        assertEquals(first, findEditorMatch(text, "雪", second, previous = true))
        assertEquals(first, findEditorMatch(text, "雪", first, includeCurrent = true))
        assertNull(findEditorMatch(text, "", first))
        assertNull(findEditorMatch(text, "missing", first))
    }

    @Test fun indentPreservesBackwardSelectionAndSkipsNextLineAtExclusiveEnd() {
        val text = "a\nb\nc"
        val edit = indentEditorLines(text, EditorSelection(4, 0), false)!!
        assertEquals("  a\n  b\nc", text.apply(edit))
        assertEquals(EditorSelection(8, 0), edit.after)
        val reverse = indentEditorLines(text.apply(edit), edit.after, true)!!
        assertEquals(text, text.apply(edit).apply(reverse))
        assertEquals(edit.before, reverse.after)
    }

    @Test fun indentAtCursorAdvancesToNextStopAndOutdentHandlesTabsAndPartialIndent() {
        val tab = indentEditorLines("a", EditorSelection(1), false)!!
        assertEquals("a ", "a".apply(tab))
        assertEquals(EditorSelection(2), tab.after)
        val text = "\tx\n y\n  z\n"
        val edit = indentEditorLines(text, EditorSelection(1, text.length), true)!!
        assertEquals("x\ny\nz\n", text.apply(edit))
        assertEquals(EditorSelection(0, 6), edit.after)
        val finalLine = indentEditorLines(text, EditorSelection(text.length), false)!!
        assertEquals(text + "  ", text.apply(finalLine))
        assertNull(indentEditorLines("x\n", EditorSelection(2), true))
    }

    @Test fun historyGroupsTypingRestoresSelectionAndDropsRedoAfterBranching() {
        val history = EditorHistory()
        fun typed(start: Int, text: String) = EditorEdit(start, "", text, EditorSelection(start), EditorSelection(start + text.length))
        history.record(typed(0, "a"), 10, true)
        history.record(typed(1, "b"), 200, true)
        val undo = history.undo()!!
        assertEquals("", "ab".apply(undo))
        assertEquals(EditorSelection(0), undo.after)
        assertEquals("ab", "".apply(history.redo()!!))
        val replaced = EditorEdit(0, "ab", "雪", EditorSelection(2, 0), EditorSelection(1))
        history.record(replaced, 400, false)
        assertEquals(EditorSelection(2, 0), history.undo()!!.after)
        history.record(typed(2, "c"), 500, true)
        assertFalse(history.canRedo)
        assertEquals("ab", "abc".apply(history.undo()!!))
    }

    @Test fun largePastesEvictOldDeltasAndSessionsHaveIndependentHistory() {
        val history = EditorHistory(budget = 6)
        val other = EditorHistory()
        fun paste(start: Int, value: String) = EditorEdit(start, "", value, EditorSelection(start), EditorSelection(start + value.length))
        history.record(paste(0, "abc"), 0, false)
        history.record(paste(3, "defg"), 1, false)
        assertFalse(other.canUndo)
        assertEquals("abc", "abcdefg".apply(history.undo()!!))
        assertFalse(history.canUndo)
        assertTrue(history.canRedo)
        history.record(paste(3, "x".repeat(8)), 2, false)
        assertFalse(history.canUndo)
        assertFalse(history.canRedo)
    }

    @Test fun returningToSessionRestoresSelectionAndHistoryEvenWhenAnotherHostHasIdenticalText() {
        val tab = EditorSession()
        val otherTab = EditorSession()
        val file = tab.open("/x", "abc")
        val edit = EditorEdit(3, "", "d", EditorSelection(3), EditorSelection(4))
        file.history.record(edit, 0, false)
        file.draft = file.draft.apply(edit)
        file.selection = EditorSelection(4, 1)
        val other = otherTab.open("/x", "abcd")
        assertFalse(other.history.canUndo)
        assertEquals(EditorSelection(0), other.selection)
        val returned = tab.open("/x", "abcd")
        assertTrue(returned === file)
        assertEquals(EditorSelection(4, 1), returned.selection)
        assertEquals("abc", returned.draft.apply(returned.history.undo()!!))
        assertTrue(tab.open("/x", "abcd").history.canRedo)
    }

    @Test fun newFileExternalDraftAndExplicitReopenEachStartFresh() {
        val tab = EditorSession()
        val first = tab.open("/one", "abc")
        first.selection = EditorSelection(2)
        val second = tab.open("/two", "abc")
        assertEquals(EditorSelection(0), second.selection)
        second.selection = EditorSelection(3)
        val replaced = tab.open("/two", "xyz")
        assertEquals(EditorSelection(0), replaced.selection)
        tab.reset()
        val reopened = tab.open("/two", "xyz")
        // A late callback from the old view still addresses the discarded document object.
        replaced.selection = EditorSelection(2)
        assertEquals(EditorSelection(0), reopened.selection)
        assertFalse(tab.isCurrent(replaced))
        assertTrue(tab.isCurrent(reopened))
    }

    private fun tokens(text: String, language: EditorLanguage, start: Int = 0, end: Int = text.length) =
        buildList { colorEditorLine(text, start, end, language) { kind, a, b -> add(kind to text.substring(a, b)) } }

    @Test fun distinguishesKeysStringsAndCommentsInCommonLanguages() {
        assertEquals(listOf(EditorToken.KEY to "\"url\"", EditorToken.STRING to "\"https://host/#a\"",
            EditorToken.KEY to "\"ok\"", EditorToken.KEYWORD to "true"),
            tokens("{\"url\": \"https://host/#a\", \"ok\": true}", EditorLanguage.JSON))
        assertEquals(listOf(EditorToken.KEY to "port", EditorToken.NUMBER to "-42", EditorToken.COMMENT to "# dev"),
            tokens("port: -42 # dev", EditorLanguage.YAML))
        assertEquals(listOf(EditorToken.STRING to "'#'", EditorToken.VARIABLE to "\$HOME", EditorToken.COMMENT to "# user"),
            tokens("echo '#' \$HOME # user", EditorLanguage.SHELL))
        assertEquals(EditorLanguage.SHELL, EditorLanguage.fromPath("/etc/.bashrc"))
        assertEquals(EditorLanguage.YAML, EditorLanguage.fromPath("/etc/FILE.YML"))
    }

    @Test fun highlightingNeverExtendsBeyondItsWindowOnHugeLines() {
        val prefix = "x".repeat(500_000)
        val text = prefix + "\"unterminated" + "y".repeat(20_000)
        assertEquals(listOf(EditorToken.STRING to "\"unte"),
            tokens(text, EditorLanguage.JSON, prefix.length, prefix.length + 5))
    }
}
