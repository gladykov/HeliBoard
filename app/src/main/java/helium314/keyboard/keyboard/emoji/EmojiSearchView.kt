// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import android.content.Context
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.keyboard.internal.keyboard_parser.getEmojiDefaultVersion
import helium314.keyboard.keyboard.internal.keyboard_parser.loadEmojiDefaultVersionsAndPopupSpecs
import helium314.keyboard.latin.AudioAndHapticFeedbackManager
import helium314.keyboard.latin.R
import helium314.keyboard.latin.RichInputMethodManager
import helium314.keyboard.latin.SingleDictionaryFacilitator
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.common.splitOnWhitespace
import helium314.keyboard.latin.dictionary.DictionaryFactory
import helium314.keyboard.latin.settings.Settings

/** One scrollable row of emoji search results, shown above the letter keyboard while searching. */
class EmojiSearchView(context: Context, attrs: AttributeSet?) : HorizontalScrollView(context, attrs) {
    private val results = LinearLayout(context)
    private val itemSize = (resources.getDimensionPixelSize(R.dimen.config_suggestions_strip_height) * 1.3f).toInt()
    private var onEmoji: (String) -> Unit = {}

    /** The text typed into the search field. */
    val query = StringBuilder()

    init {
        Settings.getValues().mColors.setBackground(this, ColorType.MAIN_BACKGROUND)
        isHorizontalScrollBarEnabled = false
        // a fling past the edge leaves a stretch that swallows the next swipe
        overScrollMode = OVER_SCROLL_NEVER
        results.orientation = LinearLayout.HORIZONTAL
        addView(results, LayoutParams(LayoutParams.WRAP_CONTENT, itemSize))
    }

    fun start(text: String, onEmoji: (String) -> Unit) {
        this.onEmoji = onEmoji
        loadEmojiDefaultVersionsAndPopupSpecs(context)
        query.clear()
        query.append(text)
        update()
    }

    fun stop() {
        query.clear()
        results.removeAllViews()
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

    private fun update() {
        results.removeAllViews()
        scrollTo(0, 0)
        // empty search shows recent emojis
        val emojis = if (query.isBlank()) RecentEmojis.get()
            else search(query.toString().lowercase(RichInputMethodManager.getInstance().currentSubtype.locale))
        emojis.map { getEmojiDefaultVersion(it) }.distinct().forEach { emoji ->
            val item = TextView(context)
            item.text = emoji
            item.gravity = Gravity.CENTER
            item.setTextSize(TypedValue.COMPLEX_UNIT_PX, itemSize * 0.55f)
            item.setOnClickListener {
                AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, it, HapticEvent.KEY_PRESS)
                if (!Settings.getValues().mIncognitoModeEnabled) RecentEmojis.add(emoji)
                onEmoji(emoji)
            }
            results.addView(item, LinearLayout.LayoutParams(itemSize, itemSize))
        }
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
