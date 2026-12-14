// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.keyboard.KeyboardLayoutSet
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.internal.KeyboardBuilder
import helium314.keyboard.keyboard.internal.KeyboardIconsSet
import helium314.keyboard.keyboard.internal.KeyboardParams
import helium314.keyboard.keyboard.internal.keyboard_parser.EMOJI_HINT_LABEL
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.keyboard.internal.keyboard_parser.getCode
import helium314.keyboard.keyboard.internal.keyboard_parser.getEmojiDefaultVersion
import helium314.keyboard.keyboard.internal.keyboard_parser.getEmojiKeyDimensions
import helium314.keyboard.keyboard.internal.keyboard_parser.getEmojiNeutralVersion
import helium314.keyboard.keyboard.internal.keyboard_parser.getEmojiPopupSpec
import helium314.keyboard.keyboard.internal.keyboard_parser.loadEmojiDefaultVersionsAndPopupSpecs
import helium314.keyboard.latin.AudioAndHapticFeedbackManager
import helium314.keyboard.latin.R
import helium314.keyboard.latin.RichInputMethodManager
import helium314.keyboard.latin.RichInputMethodSubtype
import helium314.keyboard.latin.SingleDictionaryFacilitator
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.common.splitOnWhitespace
import helium314.keyboard.latin.dictionary.DictionaryFactory
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.ToolbarKey
import helium314.keyboard.latin.utils.ResourceUtils
import helium314.keyboard.latin.utils.prefs

/** Emoji search shown above the letter keyboard: one row of results and the search field. */
class EmojiSearchView(context: Context, attrs: AttributeSet?) : LinearLayout(context, attrs) {
    private val colors = Settings.getValues().mColors
    private val query = StringBuilder()
    private val textView = TextView(context)
    private val cursor = View(context)
    private val cursorBlink = ObjectAnimator.ofFloat(cursor, "alpha", 1f, 0f).apply {
        duration = 500
        repeatMode = ValueAnimator.REVERSE
        repeatCount = ValueAnimator.INFINITE
    }
    private var resultsView: EmojiPageKeyboardView? = null
    private var resultsKeyboard: DynamicGridKeyboard? = null
    private var keyboardParams: KeyboardParams? = null
    private var keyWidth = 0f
    private var keyHeight = 0f
    private var onEmoji: (String) -> Unit = {}
    private var onClose: () -> Unit = {}

    init {
        orientation = VERTICAL
        colors.setBackground(this, ColorType.MAIN_BACKGROUND)
        val barHeight = resources.getDimensionPixelSize(R.dimen.config_suggestions_strip_height)
        val padding = barHeight / 6

        val closeButton = ImageView(context)
        closeButton.setImageDrawable(KeyboardIconsSet.instance.getNewDrawable(ToolbarKey.CLOSE_HISTORY.name, context))
        colors.setColor(closeButton, ColorType.EMOJI_SEARCH_TEXT)
        closeButton.contentDescription = resources.getString(R.string.spoken_description_action_previous)
        closeButton.setPadding(padding, padding, padding, padding)
        closeButton.setOnClickListener {
            AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, it, HapticEvent.KEY_PRESS)
            onClose()
        }

        val searchIcon = ImageView(context)
        searchIcon.setImageDrawable(KeyboardIconsSet.instance.getNewDrawable(KeyboardIconsSet.NAME_SEARCH_KEY, context))
        colors.setColor(searchIcon, ColorType.EMOJI_SEARCH_TEXT)
        searchIcon.setPadding(padding, padding, padding, padding)

        val textColor = colors.get(ColorType.EMOJI_SEARCH_TEXT)
        textView.setTextColor(textColor)
        textView.setHintTextColor(ColorUtils.blendARGB(colors.get(ColorType.EMOJI_SEARCH_BACKGROUND), textColor, 0.5f))
        textView.setHint(R.string.search_field_placeholder)
        textView.setTextSize(TypedValue.COMPLEX_UNIT_PX, barHeight * 0.4f)
        textView.isSingleLine = true
        textView.ellipsize = TextUtils.TruncateAt.START
        textView.gravity = Gravity.CENTER_VERTICAL

        cursor.setBackgroundColor(textColor)

        val field = LinearLayout(context)
        field.orientation = HORIZONTAL
        field.gravity = Gravity.CENTER_VERTICAL
        val fieldColor = colors.get(ColorType.EMOJI_SEARCH_BACKGROUND)
        field.background = GradientDrawable().apply {
            cornerRadius = barHeight / 2f
            setColor(fieldColor)
        }
        field.addView(searchIcon, LayoutParams(barHeight - 2 * padding, LayoutParams.MATCH_PARENT))
        field.addView(textView, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        field.addView(cursor, LayoutParams(padding / 2 + 1, barHeight / 2))

        val bar = LinearLayout(context)
        bar.orientation = HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.addView(closeButton, LayoutParams(barHeight, barHeight))
        bar.addView(field, LayoutParams(0, barHeight - 2 * padding, 1f).apply { marginEnd = padding })
        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, barHeight))
    }

    fun start(onEmoji: (String) -> Unit, onClose: () -> Unit) {
        this.onEmoji = onEmoji
        this.onClose = onClose
        if (resultsView == null) initResultsView()
        query.clear()
        update()
        cursorBlink.start()
    }

    fun stop() {
        cursorBlink.cancel()
        query.clear()
        textView.text = ""
    }

    fun addText(text: String) {
        query.append(text)
        update()
    }

    fun delete() {
        if (query.isEmpty()) return
        query.setLength(query.offsetByCodePoints(query.length, -1))
        update()
    }

    private fun initResultsView() {
        loadEmojiDefaultVersionsAndPopupSpecs(context)
        val keyboardWidth = ResourceUtils.getKeyboardWidth(context, Settings.getValues())
        val layoutSet = KeyboardLayoutSet.Builder(context, null, null).setSubtype(RichInputMethodSubtype.emojiSubtype)
            .setKeyboardGeometry(keyboardWidth, EmojiLayoutParams(resources).emojiKeyboardHeight).build()
        val keyboard = DynamicGridKeyboard.ofRowCount(context.prefs(), layoutSet.getKeyboard(KeyboardElement.EMOJI_RECENTS),
            1, false, keyboardWidth)
        val params = KeyboardBuilder(context, KeyboardParams()).apply { load(keyboard.mId) }.mParams
        val (width, height) = getEmojiKeyDimensions(params, context)
        keyWidth = width
        keyHeight = height
        keyboardParams = params
        resultsKeyboard = keyboard

        val view = EmojiPageKeyboardView(context, null)
        view.setKeyboard(keyboard)
        view.background = null
        view.setEmojiViewCallback(object : EmojiViewCallback {
            override fun onPressKey(key: Key) {
                AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, view, HapticEvent.KEY_PRESS)
            }

            override fun onReleaseKey(key: Key) {
                val emoji = if (key.code == KeyCode.MULTIPLE_CODE_POINTS) key.outputText else Character.toString(key.code)
                if (emoji == null) return
                if (!Settings.getValues().mIncognitoModeEnabled) RecentEmojis.add(emoji)
                onEmoji(emoji)
            }

            override fun getDescription(emoji: String): String? = if (Settings.getValues().mShowEmojiDescriptions)
                getDictionaryFacilitator(context)?.getWordProperty(getEmojiNeutralVersion(emoji))?.let {
                    if (it.mHasShortcuts) it.mShortcutTargets[0]?.mWord else null
                } else null

            override fun onRemoveRecentsKey(key: Key?) {}
        })
        addView(view, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        resultsView = view
    }

    private fun update() {
        textView.text = query
        val keyboard = resultsKeyboard ?: return
        val params = keyboardParams ?: return
        keyboard.removeAllKeys()
        // empty search shows recent emojis
        val emojis = if (query.isBlank()) RecentEmojis.get()
            else search(query.toString().lowercase(RichInputMethodManager.getInstance().currentSubtype.locale))
        emojis.forEach {
            val emoji = getEmojiDefaultVersion(it)
            val popupSpec = getEmojiPopupSpec(emoji)
            val keyParams = Key.KeyParams(emoji, emoji.getCode(), if (popupSpec != null) EMOJI_HINT_LABEL else null, popupSpec,
                Key.LABEL_FLAGS_FONT_NORMAL, params)
            keyParams.mAbsoluteWidth = keyWidth
            keyParams.mAbsoluteHeight = keyHeight
            keyboard.addKeyLast(keyParams.createKey())
        }
        resultsView?.invalidate()
    }

    private fun search(text: String): List<String> {
        val facilitator = getDictionaryFacilitator(context) ?: return emptyList()
        // avoid crash in SingleDictionaryFacilitator.getSuggestions
        if (KeyboardSwitcher.getInstance().keyboard == null) return emptyList()
        return facilitator.getSuggestions(text.splitOnWhitespace()).filter { it.isEmoji }.map { it.word }
    }

    companion object {
        private var dictionaryFacilitator: SingleDictionaryFacilitator? = null

        private fun getDictionaryFacilitator(context: Context): SingleDictionaryFacilitator? {
            val locale = RichInputMethodManager.getInstance().currentSubtype.locale
            if (dictionaryFacilitator?.isForLocale(locale) != true) {
                dictionaryFacilitator?.closeDictionaries()
                dictionaryFacilitator = createEmojiDictFacilitatorForCurrentSettings(context)
            }
            return dictionaryFacilitator
        }

        @JvmStatic
        fun closeDictionaryFacilitator() {
            dictionaryFacilitator?.closeDictionaries()
            dictionaryFacilitator = null
        }

        @JvmStatic
        fun createEmojiDictFacilitatorForCurrentSettings(context: Context): SingleDictionaryFacilitator? {
            val dict = DictionaryFactory.createEmojiDictionaryCollection(context,
                RichInputMethodManager.getInstance().currentSubtype.locale, Settings.getValues().mSecondaryLocales)
            return if (dict == null) null else SingleDictionaryFacilitator(dict)
        }
    }
}
