// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.widget.HorizontalScrollView
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.keyboard.KeyboardLayoutSet
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.internal.KeyboardBuilder
import helium314.keyboard.keyboard.internal.KeyboardParams
import helium314.keyboard.keyboard.internal.keyboard_parser.EMOJI_HINT_LABEL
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
import helium314.keyboard.latin.utils.ResourceUtils
import helium314.keyboard.latin.utils.prefs

/**
 * One scrollable row of emoji search results, shown above the letter keyboard while searching.
 * Results are keys like in the emoji view, so long press shows skin tones and descriptions.
 */
class EmojiSearchView(context: Context, attrs: AttributeSet?) : HorizontalScrollView(context, attrs), EmojiViewCallback {
    private val pageView = LayoutInflater.from(context).inflate(R.layout.emoji_keyboard_page, this, false) as EmojiPageKeyboardView
    private var templateKeyboard: Keyboard? = null
    private lateinit var keyParams: KeyboardParams
    private var keyWidth = 0f
    private var keyHeight = 0f
    private var keyStep = 1
    private var onEmoji: (String) -> Unit = {}

    /** The text typed into the search field. */
    val query = StringBuilder()

    init {
        Settings.getValues().mColors.setBackground(this, ColorType.MAIN_BACKGROUND)
        isHorizontalScrollBarEnabled = false
        // a fling past the edge leaves a stretch that swallows the next swipe
        overScrollMode = OVER_SCROLL_NEVER
        pageView.background = null
        pageView.setEmojiViewCallback(this)
        addView(pageView, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    fun start(text: String, onEmoji: (String) -> Unit) {
        this.onEmoji = onEmoji
        loadEmojiDefaultVersionsAndPopupSpecs(context)
        // settings may have changed since last time
        val width = ResourceUtils.getKeyboardWidth(context, Settings.getValues())
        val template = KeyboardLayoutSet.Builder(context, null, null).setSubtype(RichInputMethodSubtype.emojiSubtype)
            .setKeyboardGeometry(width, ResourceUtils.getKeyboardHeight(context.resources, Settings.getValues()))
            .build().getKeyboard(KeyboardElement.EMOJI_RECENTS)
        templateKeyboard = template
        val builder = KeyboardBuilder(context, KeyboardParams())
        builder.load(template.mId)
        keyParams = builder.mParams
        val (w, h) = getEmojiKeyDimensions(keyParams, context)
        keyWidth = w
        keyHeight = h
        keyStep = width / gridKeyboard(width).occupiedColumnCount
        query.clear()
        query.append(text)
        update()
    }

    fun stop() {
        query.clear()
        (pageView.keyboard as? DynamicGridKeyboard)?.removeAllKeys()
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

    // one row, as wide as needed for all results but at least as wide as the keyboard
    private fun gridKeyboard(width: Int) = DynamicGridKeyboard.ofRowCount(context.prefs(), templateKeyboard!!, 1, false, width)

    private fun update() {
        if (templateKeyboard == null) return
        scrollTo(0, 0)
        // empty search shows recent emojis
        val emojis = if (query.isBlank()) RecentEmojis.get()
            else search(query.toString().lowercase(RichInputMethodManager.getInstance().currentSubtype.locale))
        val shown = emojis.map { getEmojiDefaultVersion(it) }.distinct()
        val keyboardWidth = ResourceUtils.getKeyboardWidth(context, Settings.getValues())
        val keyboard = gridKeyboard(maxOf(keyboardWidth, shown.size * keyStep))
        shown.forEach { emoji ->
            val popupSpec = getEmojiPopupSpec(emoji)
            val params = Key.KeyParams(emoji, emoji.getCode(), if (popupSpec != null) EMOJI_HINT_LABEL else null, popupSpec,
                Key.LABEL_FLAGS_FONT_NORMAL, keyParams)
            params.mAbsoluteWidth = keyWidth
            params.mAbsoluteHeight = keyHeight
            keyboard.addKeyLast(params.createKey())
        }
        pageView.setKeyboard(keyboard)
        pageView.requestLayout()
    }

    override fun onPressKey(key: Key) {
        AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(key.code, this, HapticEvent.KEY_PRESS)
    }

    override fun onReleaseKey(key: Key) {
        val emoji = key.outputText ?: String(Character.toChars(key.code))
        if (!Settings.getValues().mIncognitoModeEnabled) RecentEmojis.add(emoji)
        onEmoji(emoji)
    }

    override fun getDescription(emoji: String): String? {
        if (!Settings.getValues().mShowEmojiDescriptions) return null
        val property = getDictionaryFacilitator(context)?.getWordProperty(getEmojiNeutralVersion(emoji)) ?: return null
        return if (property.mHasShortcuts) property.mShortcutTargets[0]?.mWord else null
    }

    override fun onRemoveRecentsKey(key: Key?) {}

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
