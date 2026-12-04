package com.github.tvbox.osc.mobile.ext.ssh

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.os.SystemClock
import android.text.Editable
import android.text.InputType
import android.text.Layout
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.editableText
import androidx.compose.ui.semantics.focused
import androidx.compose.ui.semantics.insertTextAtCursor
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.requestFocus
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setSelection
import androidx.compose.ui.semantics.setText
import androidx.compose.ui.semantics.textSelectionRange
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlin.math.ceil
import kotlin.math.roundToInt

@Composable
internal fun CodeEditor(
    document: TextDocument, draft: String, busy: Boolean, error: String?,
    onChange: (String) -> Unit, onSave: () -> Unit, onBack: () -> Unit,
) = CodeEditor(document, draft, busy, error, onChange, onSave, onBack, remember { EditorSession() })

@Composable
internal fun CodeEditor(
    document: TextDocument, draft: String, busy: Boolean, error: String?,
    onChange: (String) -> Unit, onSave: () -> Unit, onBack: () -> Unit, session: EditorSession,
) {
    val file = session.open(document.path, draft)
    key(file) {
        DocumentEditor(document, file, draft, busy, error,
            onChange = { if (session.isCurrent(file)) onChange(it) }, onSave = onSave, onBack = onBack)
    }
}

@Composable
private fun DocumentEditor(
    document: TextDocument, file: EditorSession.Document, draft: String, busy: Boolean, error: String?,
    onChange: (String) -> Unit, onSave: () -> Unit, onBack: () -> Unit,
) {
    val context = LocalContext.current
    val language = remember(document.path) { EditorLanguage.fromPath(document.path) }
    val editor = remember(context) { EditorPane(context, language, file) }
    val colors = MaterialTheme.colorScheme
    val palette = sshPalette()
    val ink = remember(colors) {
        EditorInk(colors.onSurface.toArgb(), colors.surfaceContainerLow.toArgb(), colors.onSurfaceVariant.toArgb(),
            colors.outlineVariant.toArgb(), colors.primary.toArgb(), colors.primary.copy(alpha = .24f).toArgb(),
            colors.surface.luminance() < .45f)
    }
    val dirty = remember(draft, document.text) { draft != document.text }
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var missed by remember(draft) { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    fun openSearch() {
        val selection = editor.selection
        if (selection.last - selection.first in 1..160) {
            val selected = editor.snapshot.substring(selection.first, selection.last)
            if ('\n' !in selected) query = selected
        }
        searching = true
        missed = false
    }
    fun find(previous: Boolean = false, includeCurrent: Boolean = false) {
        missed = !editor.find(query, previous, includeCurrent) && query.isNotEmpty()
    }
    val semanticText = remember(draft) { AnnotatedString(draft) }
    Surface(Modifier.fillMaxSize(), color = colors.surface) {
        BoxWithConstraints(Modifier.fillMaxSize().imePadding()) {
            val wide = maxWidth >= 600.dp
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    SshIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "返回", onBack, enabled = !busy, size = 40.dp)
                    Spacer(Modifier.width(6.dp))
                    Column(Modifier.weight(1f)) {
                        Text(document.path, Modifier.horizontalScroll(rememberScrollState(), reverseScrolling = true),
                            style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace,
                            softWrap = false, maxLines = 1)
                        val state = when { busy -> "保存中…"; dirty -> "未保存"; else -> "已保存" }
                        Text("${language.label} · $state", style = MaterialTheme.typography.labelSmall,
                            color = if (dirty) palette.accent else palette.secondary, maxLines = 1)
                    }
                    if (wide) {
                        SshSoftPill(text = "撤销", onClick = { editor.undo() }, modifier = if (!busy && editor.canUndo) Modifier else Modifier.alpha(0.4f))
                        Spacer(Modifier.width(6.dp))
                        SshSoftPill(text = "重做", onClick = { editor.redo() }, modifier = if (!busy && editor.canRedo) Modifier else Modifier.alpha(0.4f))
                        Spacer(Modifier.width(6.dp))
                    }
                    SshIconButton(Icons.Rounded.Search, "查找", { openSearch() }, size = 40.dp)
                    Box {
                        SshIconButton(Icons.Rounded.MoreVert, "编辑命令", { menu = true }, size = 40.dp)
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            if (!wide) {
                                DropdownMenuItem(text = { Text("撤销") }, enabled = !busy && editor.canUndo,
                                    onClick = { menu = false; editor.undo() })
                                DropdownMenuItem(text = { Text("重做") }, enabled = !busy && editor.canRedo,
                                    onClick = { menu = false; editor.redo() })
                            }
                            DropdownMenuItem(text = { Text("增加缩进") }, enabled = !busy,
                                onClick = { menu = false; editor.indent(false) })
                            DropdownMenuItem(text = { Text("减少缩进") }, enabled = !busy,
                                onClick = { menu = false; editor.indent(true) })
                        }
                    }
                    Spacer(Modifier.width(6.dp))
                    SshButton(text = "保存", onClick = onSave, enabled = dirty && !busy, height = 36.dp)
                }
                SshHairline()
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (error != null) Box(Modifier.fillMaxWidth().padding(8.dp).heightIn(max = 72.dp).verticalScroll(rememberScrollState())
                    .semantics { liveRegion = LiveRegionMode.Polite }) {
                    SshWarningStrip(error.ifBlank { "保存失败" })
                }
                if (searching) {
                    val focus = remember { FocusRequester() }
                    LaunchedEffect(Unit) { focus.requestFocus() }
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        BasicTextField(value = query, onValueChange = { query = it; find(includeCurrent = true) },
                            modifier = Modifier.weight(1f).focusRequester(focus).semantics { contentDescription = "查找内容" },
                            singleLine = true, textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface),
                            cursorBrush = SolidColor(colors.primary), keyboardOptions = KeyboardOptions(autoCorrectEnabled = false,
                                imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { find() }),
                            decorationBox = { field -> Box { if (query.isEmpty()) Text("查找文本", style = MaterialTheme.typography.bodyMedium,
                                color = colors.onSurfaceVariant); field() } })
                        if (missed) Text("无匹配", maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = palette.bad, style = MaterialTheme.typography.labelSmall)
                        SshIconButton(Icons.Rounded.KeyboardArrowUp, "上一个", { find(previous = true) }, enabled = query.isNotEmpty(), size = 36.dp)
                        SshIconButton(Icons.Rounded.KeyboardArrowDown, "下一个", { find() }, enabled = query.isNotEmpty(), size = 36.dp)
                        SshIconButton(Icons.Rounded.Close, "关闭查找", { searching = false; editor.clearMatch(); editor.focusText() }, size = 36.dp)
                    }
                    SshHairline()
                }
                // The same actions drive native editing, accessibility, and Compose text input tests.
                Box(Modifier.fillMaxWidth().weight(1f).semantics {
                    contentDescription = "文件内容"
                    editableText = semanticText
                    val selection = editor.selection
                    textSelectionRange = TextRange(selection.anchor, selection.caret)
                    focused = editor.textFocused
                    requestFocus { editor.focusText() }
                    if (busy) disabled() else {
                        setText { editor.replace(0, editor.snapshot.length, it.text) }
                        insertTextAtCursor { editor.replace(editor.selection.first, editor.selection.last, it.text) }
                        setSelection { start, end, _ -> editor.select(EditorSelection(start, end)) }
                    }
                }) {
                    AndroidView(factory = { editor }, modifier = Modifier.fillMaxSize(), update = { pane ->
                        pane.onChange = onChange
                        pane.onFind = { openSearch() }
                        pane.onSave = { if (dirty && !busy) onSave() }
                        pane.sync(busy, ink)
                    })
                }
            }
        }
    }
}

private data class EditorInk(val text: Int, val gutter: Int, val muted: Int, val divider: Int, val accent: Int,
                             val match: Int, val dark: Boolean) {
    // key, string, number, keyword, comment, variable; only foreground spans, never font metrics.
    val tokens = if (dark) intArrayOf(0xff91caff.toInt(), 0xffa4daaa.toInt(), 0xffffc686.toInt(),
        0xffd2b5ff.toInt(), muted, 0xffffb4c5.toInt()) else intArrayOf(0xff18598b.toInt(), 0xff23643c.toInt(),
        0xff86430e.toInt(), 0xff713c94.toInt(), muted, 0xff95385b.toInt())
}

private class CodeInput(context: Context) : EditText(context) {
    var selectionChanged: ((Int, Int) -> Unit)? = null
    var shortcut: ((Int, KeyEvent) -> Boolean)? = null
    var undoRedo: ((Boolean) -> Boolean)? = null
    var coloring = false

    // TextView requests a new intrinsic width even for color-only span changes. Those spans
    // cannot affect metrics. Keep its draw invalidations and reuse the existing text layout.
    override fun requestLayout() { if (!coloring) super.requestLayout() }

    private fun keepSelection(block: () -> Unit) {
        val start = selectionStart
        val end = selectionEnd
        block()
        if (start >= 0 && end >= 0 && start != end && start <= length() && end <= length() &&
            (selectionStart != start || selectionEnd != end)) setSelection(start, end)
    }

    override fun onFocusChanged(focused: Boolean, direction: Int, previous: Rect?) {
        if (focused) super.onFocusChanged(true, direction, previous)
        else keepSelection { super.onFocusChanged(false, direction, previous) }
    }

    override fun onDetachedFromWindow() = keepSelection { super.onDetachedFromWindow() }
    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        selectionChanged?.invoke(selStart, selEnd)
    }
    override fun onKeyShortcut(keyCode: Int, event: KeyEvent): Boolean =
        shortcut?.invoke(keyCode, event) == true || super.onKeyShortcut(keyCode, event)

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_TAB && shortcut?.invoke(keyCode, event) == true) return true
        return super.onKeyDown(keyCode, event)
    }
    override fun onTextContextMenuItem(id: Int): Boolean = when (id) {
        android.R.id.paste -> super.onTextContextMenuItem(android.R.id.pasteAsPlainText)
        android.R.id.undo -> undoRedo?.invoke(false) == true
        android.R.id.redo -> undoRedo?.invoke(true) == true
        else -> super.onTextContextMenuItem(id)
    }
}

private class EditorPane(context: Context, private val language: EditorLanguage,
                         private val file: EditorSession.Document) : LinearLayout(context) {
    private val input = CodeInput(context)
    private val across = HorizontalScrollView(context)
    private val history = file.history
    private val numberPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gutter: View = object : View(context) {
        override fun onDraw(canvas: Canvas) = drawNumbers(canvas)
    }
    private var lines = 1 + file.draft.count { it == '\n' }
    private var restoreCaret = file.selection.caret != 0
    private var applying = false
    private var ink: EditorInk? = null
    private var match: BackgroundColorSpan? = null
    private val tokens = ArrayList<ForegroundColorSpan>()
    private var coloredFirst = -1
    private var coloredLast = -1
    private var coloredColumn = -1
    private var queued = false
    private val colorFrame = Runnable { queued = false; colorViewport() }

    var onChange: (String) -> Unit = {}
    var onFind: () -> Unit = {}
    var onSave: () -> Unit = {}
    val snapshot get() = file.draft
    var selection by mutableStateOf(file.selection)
        private set
    var textFocused by mutableStateOf(false)
        private set
    var canUndo by mutableStateOf(history.canUndo)
        private set
    var canRedo by mutableStateOf(history.canRedo)
        private set

    init {
        orientation = HORIZONTAL
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        gutter.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        input.apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_NONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
            setSingleLine(false)
            // The outer scroll view measures the intrinsic line width, including tabs and fallback glyphs.
            setHorizontallyScrolling(false)
            gravity = Gravity.TOP or Gravity.LEFT
            textDirection = View.TEXT_DIRECTION_LTR
            breakStrategy = Layout.BREAK_STRATEGY_SIMPLE
            hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
            typeface = Typeface.MONOSPACE
            textSize = 15f
            includeFontPadding = false
            setLineSpacing(dp(3).toFloat(), 1f)
            background = null
            setPadding(dp(9), dp(8), dp(9), dp(8))
            isVerticalScrollBarEnabled = true
            isSaveEnabled = false
            contentDescription = "文件内容"
            setText(snapshot)
            setSelection(file.selection.anchor, file.selection.caret)
        }
        numberPaint.typeface = Typeface.MONOSPACE
        numberPaint.textSize = input.textSize * .82f
        numberPaint.textAlign = Paint.Align.RIGHT
        addView(gutter, LayoutParams(gutterWidth(), MATCH_PARENT))
        across.isFillViewport = true
        across.addView(input, FrameLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT))
        addView(across, LayoutParams(0, MATCH_PARENT, 1f))
        input.selectionChanged = { start, end ->
            if (start >= 0 && end >= 0) {
                selection = EditorSelection(start, end)
                file.selection = selection
                gutter.invalidate()
            }
        }
        input.onFocusChangeListener = OnFocusChangeListener { _, hasFocus -> textFocused = hasFocus }
        input.setOnScrollChangeListener { _, _, _, _, _ -> gutter.invalidate(); queueColor() }
        across.setOnScrollChangeListener { _, _, _, _, _ -> queueColor() }
        input.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> gutter.invalidate(); queueColor() }
        input.undoRedo = { forward -> if (forward) redo() else undo() }
        input.shortcut = { code, event ->
            when {
                code == KeyEvent.KEYCODE_TAB && !event.isCtrlPressed && !event.isAltPressed -> { indent(event.isShiftPressed); true }
                !event.isCtrlPressed || event.isAltPressed -> false
                code == KeyEvent.KEYCODE_Z -> { if (event.isShiftPressed) redo() else undo(); true }
                code == KeyEvent.KEYCODE_Y -> { redo(); true }
                code == KeyEvent.KEYCODE_F -> { onFind(); true }
                code == KeyEvent.KEYCODE_S -> { onSave(); true }
                else -> false
            }
        }
        input.addTextChangedListener(object : TextWatcher {
            private var removed = ""
            private var before = EditorSelection(0)
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {
                if (applying) return
                removed = s.subSequence(start, start + count).toString()
                before = selection
            }
            override fun onTextChanged(s: CharSequence, start: Int, beforeCount: Int, count: Int) {
                if (applying) return
                val inserted = s.subSequence(start, start + count).toString()
                val edit = EditorEdit(start, removed, inserted, before, EditorSelection(start + count))
                history.record(edit, SystemClock.uptimeMillis(), typing = true)
                updateLineCount(edit)
            }
            override fun afterTextChanged(s: Editable) {
                if (!applying) publish()
            }
        })
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (restoreCaret && input.layout != null) {
            restoreCaret = false
            reveal(selection.caret)
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
    private fun gutterWidth() = ceil(numberPaint.measureText("0") * maxOf(2, lines.toString().length)).toInt() + dp(16)

    private fun resizeGutter() {
        val params = gutter.layoutParams
        val width = gutterWidth()
        if (params.width != width) { params.width = width; gutter.layoutParams = params }
        gutter.invalidate()
    }

    private fun updateLineCount(edit: EditorEdit) {
        lines += edit.inserted.count { it == '\n' } - edit.removed.count { it == '\n' }
        resizeGutter()
    }

    fun sync(busy: Boolean, palette: EditorInk) {
        if (ink != palette) {
            ink = palette
            input.setTextColor(palette.text)
            input.highlightColor = palette.match
            gutter.setBackgroundColor(palette.gutter)
            coloredFirst = -1
            queueColor()
        }
        input.isEnabled = !busy
    }

    fun focusText() = input.requestFocus()

    fun select(range: EditorSelection): Boolean {
        val length = input.length()
        if (range.first < 0 || range.last > length) return false
        input.setSelection(range.anchor, range.caret)
        return true
    }

    fun replace(start: Int, end: Int, text: String): Boolean {
        if (!input.isEnabled || start < 0 || end !in start..snapshot.length) return false
        val edit = EditorEdit(start, snapshot.substring(start, end), text, selection, EditorSelection(start + text.length))
        return applyEdit(edit, record = true)
    }

    fun undo() = input.isEnabled && history.undo()?.let { applyEdit(it, record = false) } == true
    fun redo() = input.isEnabled && history.redo()?.let { applyEdit(it, record = false) } == true
    fun indent(outdent: Boolean) {
        if (input.isEnabled) indentEditorLines(snapshot, selection, outdent)?.let { applyEdit(it, record = true) }
    }

    private fun applyEdit(edit: EditorEdit, record: Boolean): Boolean {
        val buffer = input.editableText
        val composing = BaseInputConnection.getComposingSpanStart(buffer) >= 0
        input.beginBatchEdit()
        applying = true
        try {
            if (composing) BaseInputConnection.removeComposingSpans(buffer)
            buffer.replace(edit.start, edit.start + edit.removed.length, edit.inserted)
            input.setSelection(edit.after.anchor, edit.after.caret)
            if (record) history.record(edit, SystemClock.uptimeMillis(), typing = false)
            updateLineCount(edit)
        } finally {
            input.endBatchEdit()
            applying = false
        }
        publish()
        if (composing) context.getSystemService(InputMethodManager::class.java)?.restartInput(input)
        reveal(edit.after.caret)
        return true
    }

    private fun publish() {
        clearMatch()
        file.draft = input.editableText.toString()
        canUndo = history.canUndo
        canRedo = history.canRedo
        coloredFirst = -1
        queueColor()
        onChange(snapshot)
    }

    fun clearMatch() {
        match?.let { input.editableText.removeSpan(it) }
        match = null
    }

    fun find(query: String, previous: Boolean, includeCurrent: Boolean): Boolean {
        clearMatch()
        val hit = findEditorMatch(snapshot, query, selection, previous, includeCurrent) ?: return false
        select(hit)
        ink?.let { palette ->
            match = BackgroundColorSpan(palette.match).also {
                input.editableText.setSpan(it, hit.first, hit.last, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        reveal(hit.first)
        return true
    }

    private fun reveal(offset: Int) {
        input.bringPointIntoView(offset)
        val layout = input.layout ?: return
        val line = layout.getLineForOffset(offset)
        val left = layout.getPrimaryHorizontal(offset).toInt() + input.totalPaddingLeft
        val top = layout.getLineTop(line) + input.totalPaddingTop - input.scrollY
        input.requestRectangleOnScreen(Rect(left, top, left + dp(12), top + input.lineHeight), true)
    }

    private fun drawNumbers(canvas: Canvas) {
        val palette = ink ?: return
        val layout = input.layout ?: return
        val y = input.totalPaddingTop - input.scrollY
        val first = layout.getLineForVertical(-y)
        val last = layout.getLineForVertical(gutter.height - y)
        val current = layout.getLineForOffset(input.selectionEnd.coerceIn(0, input.length()))
        for (line in first..last) {
            numberPaint.color = if (line == current) palette.accent else palette.muted
            canvas.drawText((line + 1).toString(), (gutter.width - dp(8)).toFloat(),
                (y + layout.getLineBaseline(line)).toFloat(), numberPaint)
        }
        numberPaint.color = palette.divider
        canvas.drawRect((gutter.width - 1).toFloat(), 0f, gutter.width.toFloat(), gutter.height.toFloat(), numberPaint)
    }

    private fun queueColor() {
        if (language == EditorLanguage.TEXT || queued || !isAttachedToWindow) return
        queued = true
        postOnAnimation(colorFrame)
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); queueColor() }
    override fun onDetachedFromWindow() {
        removeCallbacks(colorFrame)
        queued = false
        super.onDetachedFromWindow()
    }

    private fun colorViewport() {
        val layout = input.layout ?: return
        val palette = ink ?: return
        if (input.height == 0 || layout.text.length != snapshot.length) return
        val y = input.scrollY - input.totalPaddingTop
        val first = layout.getLineForVertical(y) / 8 * 8
        val last = minOf(layout.lineCount - 1, layout.getLineForVertical(y + input.height) / 8 * 8 + 7, first + 127)
        val column = (across.scrollX / input.paint.measureText("0").coerceAtLeast(1f)).toInt() / 128 * 128
        if (coloredFirst == first && coloredLast == last && coloredColumn == column) return
        coloredFirst = first
        coloredLast = last
        coloredColumn = column
        input.coloring = true
        try {
            updateTokenSpans(layout, palette, first, last, column)
        } finally { input.coloring = false }
    }

    private data class RangeColor(val start: Int, val end: Int, val color: Int)

    private fun updateTokenSpans(layout: Layout, palette: EditorInk, first: Int, last: Int, column: Int) {
        val buffer = input.editableText
        // Android shifts existing spans with edits. Keep the ones that still describe the same token.
        val previous = HashMap<RangeColor, ForegroundColorSpan>(tokens.size)
        for (span in tokens) {
            val start = buffer.getSpanStart(span)
            if (start >= 0) {
                val key = RangeColor(start, buffer.getSpanEnd(span), span.foregroundColor)
                previous.put(key, span)?.let { buffer.removeSpan(it) }
            }
        }
        tokens.clear()
        // Per frame: at most 24 Ki characters and 768 color spans, even for a single minified line.
        val perLine = (24576 / (last - first + 1)).coerceAtMost(3072)
        for (line in first..last) {
            if (tokens.size >= 768) break
            val lineStart = layout.getLineStart(line)
            val end = layout.getLineEnd(line).coerceAtMost(snapshot.length)
            val start = if (end - lineStart <= perLine) lineStart else lineStart + (column - 128).coerceAtLeast(0)
            if (start >= end) continue
            colorEditorLine(snapshot, start, minOf(start + perLine, end), language) { kind, from, to ->
                if (tokens.size < 768) {
                    val color = palette.tokens[kind.ordinal]
                    val span = previous.remove(RangeColor(from, to, color)) ?: ForegroundColorSpan(color).also {
                        buffer.setSpan(it, from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    tokens.add(span)
                }
            }
        }
        previous.values.forEach { buffer.removeSpan(it) }
    }
}
