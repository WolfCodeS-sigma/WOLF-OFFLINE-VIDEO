package com.wolfcodes.offline

import android.content.Context
import android.graphics.Typeface
import android.util.Log

/**
 * The film's typeface: Aref Ruqaa Ink, the font the roadmap decides (section 13) and budgets.
 *
 * The app shipped no font at all until now, and the text layer drew with the system's serif -
 * a decided item that was never implemented. The file is an OFL asset under `assets/fonts/`,
 * recorded in the asset registry with its licence; a missing or unreadable file falls back to
 * the system serif rather than failing the export, and the log says which one was used.
 */
internal object WolfFilmTypeface {

    private const val TAG = "WolfFilmTypeface"
    const val ASSET = "fonts/ArefRuqaaInk-Regular.ttf"

    fun load(context: Context): Typeface? = try {
        Typeface.createFromAsset(context.assets, ASSET).also {
            Log.i(TAG, "stage: film typeface = $ASSET")
        }
    } catch (error: Exception) {
        Log.w(TAG, "stage: $ASSET could not be loaded, the system serif is used instead", error)
        null
    }
}
