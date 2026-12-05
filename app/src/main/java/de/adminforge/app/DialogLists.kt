package de.adminforge.app

import android.content.Context
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter

/**
 * Two-line entries (title + smaller, dimmed subtitle) with some air between them for AlertDialog
 * lists. The platform's dialog rows have no vertical padding, so multi-line entries ran together.
 * Pass the dialog builder's context so the colors come from the dialog theme.
 */
object DialogLists {

    fun twoLine(context: Context, title: String, subtitle: String): CharSequence {
        val text = SpannableStringBuilder(title)
        if (subtitle.isBlank()) return text
        text.append("\n")
        val start = text.length
        text.append(subtitle)
        text.setSpan(RelativeSizeSpan(0.85f), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        text.setSpan(ForegroundColorSpan(secondaryColor(context)), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return text
    }

    fun adapter(context: Context, items: List<CharSequence>, singleChoice: Boolean): ArrayAdapter<CharSequence> {
        val layout = if (singleChoice) androidx.appcompat.R.layout.select_dialog_singlechoice_material
        else androidx.appcompat.R.layout.select_dialog_item_material
        val pad = (10 * context.resources.displayMetrics.density).toInt()
        return object : ArrayAdapter<CharSequence>(context, layout, android.R.id.text1, items) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
                super.getView(position, convertView, parent).apply {
                    setPadding(paddingLeft, pad, paddingRight, pad)
                }
        }
    }

    private fun secondaryColor(context: Context): Int {
        val value = TypedValue()
        return if (context.theme.resolveAttribute(android.R.attr.textColorSecondary, value, true)) {
            if (value.resourceId != 0) context.getColor(value.resourceId) else value.data
        } else 0xB3FFFFFF.toInt()
    }
}
