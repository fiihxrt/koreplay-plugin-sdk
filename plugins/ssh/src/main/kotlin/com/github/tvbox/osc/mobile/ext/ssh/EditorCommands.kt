package com.github.tvbox.osc.mobile.ext.ssh

import java.util.ArrayDeque
import java.util.Locale
import kotlin.math.min

internal data class EditorSelection(val anchor: Int, val caret: Int = anchor) {
    val first get() = minOf(anchor, caret)
    val last get() = maxOf(anchor, caret)
}

/** Owned by one SSH tab. A detached editor can only mutate its own document state. */
internal class EditorSession {
    internal class Document(val path: String, var draft: String) {
        val history = EditorHistory()
        var selection = EditorSelection(0)
    }

    private var current: Document? = null

    fun reset() { current = null }
    internal fun isCurrent(document: Document) = current === document

    internal fun open(path: String, draft: String): Document {
        val existing = current
        if (existing != null && existing.path == path && existing.draft == draft) return existing
        return Document(path, draft).also { current = it }
    }
}

internal data class EditorEdit(
    val start: Int, val removed: String, val inserted: String,
    val before: EditorSelection, val after: EditorSelection,
) {
    val cost get() = removed.length + inserted.length
    fun inverse() = EditorEdit(start, inserted, removed, after, before)
}

/** Both stacks share the same budget. Only the changed range is retained. */
internal class EditorHistory(private val budget: Int = 2 * 1024 * 1024, private val limit: Int = 160) {
    private val past = ArrayDeque<EditorEdit>()
    private val future = ArrayDeque<EditorEdit>()
    private var cost = 0
    private var lastTypingTime = -2000L
    val canUndo get() = past.isNotEmpty()
    val canRedo get() = future.isNotEmpty()

    fun record(edit: EditorEdit, time: Long, typing: Boolean) {
        if (edit.removed == edit.inserted) return
        while (future.isNotEmpty()) cost -= future.removeLast().cost
        val previous = past.peekLast()
        val letter = typing && edit.removed.isEmpty() && edit.inserted.length == 1 && !edit.inserted[0].isWhitespace()
        val merge = letter && time - lastTypingTime in 0L..900L && previous != null &&
            previous.removed.isEmpty() && previous.inserted.length < 64 && previous.after == edit.before &&
            previous.start + previous.inserted.length == edit.start
        lastTypingTime = if (letter) time else -2000L
        if (merge) {
            val prior = past.removeLast()
            past.addLast(prior.copy(inserted = prior.inserted + edit.inserted, after = edit.after))
        } else past.addLast(edit)
        cost += edit.cost
        while (past.size > limit || cost > budget) cost -= past.removeFirst().cost
    }

    fun undo(): EditorEdit? {
        val edit = past.pollLast() ?: return null
        future.addLast(edit)
        lastTypingTime = -2000L
        return edit.inverse()
    }

    fun redo(): EditorEdit? {
        val edit = future.pollLast() ?: return null
        past.addLast(edit)
        lastTypingTime = -2000L
        return edit
    }
}

internal fun findEditorMatch(text: String, query: String, selection: EditorSelection,
                            previous: Boolean = false, includeCurrent: Boolean = false): EditorSelection? {
    if (query.isEmpty() || query.length > text.length) return null
    val index = if (previous) {
        val start = selection.first - query.length
        val hit = if (start >= 0) text.lastIndexOf(query, start) else -1
        if (hit >= 0) hit else text.lastIndexOf(query)
    } else {
        val hit = text.indexOf(query, if (includeCurrent) selection.first else selection.last)
        if (hit >= 0) hit else text.indexOf(query)
    }
    return if (index < 0) null else EditorSelection(index, index + query.length)
}

private const val INDENT = "  "

internal fun indentEditorLines(text: String, selection: EditorSelection, outdent: Boolean): EditorEdit? {
    val first = selection.first
    val firstLine = text.lastIndexOf('\n', first - 1) + 1
    if (first == selection.last && !outdent) {
        val spaces = INDENT.take(INDENT.length - (first - firstLine) % INDENT.length)
        return EditorEdit(first, "", spaces, selection, EditorSelection(first + spaces.length))
    }
    // An exclusive end at the beginning of the next line leaves that line untouched.
    val lastChar = if (first == selection.last) first else selection.last - 1
    val lastLine = text.lastIndexOf('\n', lastChar - 1) + 1
    var line = firstLine
    var copied = firstLine
    var anchor = selection.anchor
    var caret = selection.caret
    val replacement = StringBuilder()
    while (true) {
        var spaces = 0
        if (outdent) {
            if (line < text.length && text[line] == '\t') spaces = 1
            else while (spaces < INDENT.length && line + spaces < text.length && text[line + spaces] == ' ') spaces++
        }
        replacement.append(text, copied, line)
        if (!outdent) replacement.append(INDENT)
        fun shift(offset: Int): Int = when {
            offset < line -> 0
            outdent -> -min(spaces, offset - line)
            offset == first && offset == line -> 0
            else -> INDENT.length
        }
        anchor += shift(selection.anchor)
        caret += shift(selection.caret)
        copied = line + spaces
        if (line == lastLine) break
        line = text.indexOf('\n', line) + 1
    }
    val removed = text.substring(firstLine, copied)
    val inserted = replacement.toString()
    return if (removed == inserted) null else EditorEdit(firstLine, removed, inserted, selection, EditorSelection(anchor, caret))
}

internal enum class EditorLanguage(val label: String) {
    JSON("JSON"), YAML("YAML"), SHELL("Shell"), CONFIG("配置"), PYTHON("Python"), CODE("代码"), SQL("SQL"), TEXT("文本");

    companion object {
        fun fromPath(path: String): EditorLanguage {
            val name = path.substringAfterLast('/').lowercase(Locale.ROOT)
            return when (name.substringAfterLast('.', name)) {
                "json", "jsonl", "ndjson", "jsonc" -> JSON
                "yml", "yaml" -> YAML
                "sh", "bash", "zsh", "bashrc", "zshrc", "profile", "dockerfile", "makefile" -> SHELL
                "ini", "toml", "env", "conf", "cfg", "properties", "editorconfig" -> CONFIG
                "py" -> PYTHON
                "sql" -> SQL
                "c", "h", "cpp", "js", "jsx", "ts", "tsx", "kt", "kts", "java", "go", "rs", "css" -> CODE
                else -> TEXT
            }
        }
    }
}

internal enum class EditorToken { KEY, STRING, NUMBER, KEYWORD, COMMENT, VARIABLE }

private val keywords = setOf("true", "false", "null", "yes", "no", "on", "off", "nil", "none", "if", "then", "else",
    "elif", "fi", "case", "esac", "for", "in", "do", "done", "while", "function", "return", "export", "local",
    "class", "import", "from", "def", "val", "var", "let", "const", "fun", "when", "try", "catch", "throw", "new",
    "select", "where", "insert", "update", "delete", "into", "join", "and", "or", "as", "order", "by", "group")

/** Scan only [start, end) of one line, including all lookahead and string/comment scans. */
internal fun colorEditorLine(text: String, start: Int, end: Int, language: EditorLanguage,
                             emit: (EditorToken, Int, Int) -> Unit) {
    if (language == EditorLanguage.TEXT) return
    val hash = language in hashLanguages
    val slash = language == EditorLanguage.CODE || language == EditorLanguage.JSON
    val keys = language == EditorLanguage.CONFIG || language == EditorLanguage.YAML || language == EditorLanguage.JSON
    fun followedByKeySeparator(offset: Int): Boolean {
        if (!keys) return false
        var i = offset
        while (i < end && (text[i] == ' ' || text[i] == '\t')) i++
        return i < end && (text[i] == ':' || (text[i] == '=' && language == EditorLanguage.CONFIG))
    }
    var i = start
    while (i < end) {
        val begin = i
        val ch = text[i++]
        val next = if (i < end) text[i] else '\u0000'
        val kind = when {
            (hash && ch == '#' && (language == EditorLanguage.PYTHON || begin == 0 || text[begin - 1].isWhitespace())) ||
                (language == EditorLanguage.CONFIG && ch == ';') || (slash && ch == '/' && next == '/') ||
                (language == EditorLanguage.SQL && ch == '-' && next == '-') -> { i = end; EditorToken.COMMENT }
            ch == '"' || ch == '\'' || ch == '`' -> {
                while (i < end) {
                    val c = text[i++]
                    if (c == '\\' && i < end) i++ else if (c == ch) break
                }
                if (followedByKeySeparator(i)) EditorToken.KEY else EditorToken.STRING
            }
            ch == '$' && language == EditorLanguage.SHELL -> {
                if (next == '{') { i++; while (i < end && text[i] != '}') i++; if (i < end) i++ }
                else while (i < end && (text[i].isLetterOrDigit() || text[i] == '_')) i++
                EditorToken.VARIABLE
            }
            ch.isDigit() || (ch == '-' && next.isDigit()) -> {
                while (i < end && (text[i].isDigit() || text[i] in ".eExXabcdefABCDEF_" ||
                            (text[i] in "+-" && text[i - 1] in "eE"))) i++
                EditorToken.NUMBER
            }
            ch.isLetter() || ch == '_' -> {
                while (i < end && (text[i].isLetterOrDigit() || text[i] == '_' || (keys && text[i] in ".-"))) i++
                when {
                    followedByKeySeparator(i) -> EditorToken.KEY
                    i - begin <= 12 && text.substring(begin, i).lowercase(Locale.ROOT) in keywords -> EditorToken.KEYWORD
                    else -> null
                }
            }
            else -> null
        }
        if (kind != null) emit(kind, begin, i)
    }
}

private val hashLanguages = setOf(EditorLanguage.SHELL, EditorLanguage.YAML, EditorLanguage.CONFIG, EditorLanguage.PYTHON)
