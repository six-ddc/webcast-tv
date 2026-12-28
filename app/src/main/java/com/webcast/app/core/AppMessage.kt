package com.webcast.app.core

import android.content.Context
import androidx.annotation.StringRes
import com.webcast.app.R
import org.json.JSONObject

/**
 * Messages that one device may send to another. They travel as a code, so each device shows them
 * in its own language. The text sent along is for versions that do not know the code.
 */
enum class AppMessage(@StringRes private val textId: Int) {
    NOT_CONNECTED(R.string.msg_not_connected),
    TV_OUTDATED(R.string.msg_tv_outdated),
    TV_UNREACHABLE(R.string.msg_tv_unreachable),
    TV_FAILED(R.string.msg_tv_failed),
    SIZE_UNKNOWN(R.string.msg_size_unknown),
    FILE_UNREADABLE(R.string.msg_file_unreadable),
    NO_SPACE(R.string.msg_no_space),
    FILE_EMPTY(R.string.msg_file_empty),
    INTERRUPTED(R.string.msg_interrupted),
    SAVE_FAILED(R.string.msg_save_failed),
    UNSUPPORTED_ACTION(R.string.msg_unsupported_action),
    FILE_GONE(R.string.msg_file_gone),
    DELETE_FAILED(R.string.msg_delete_failed),
    OPEN_TV_APP(R.string.msg_open_tv_app),
    CANNOT_OPEN(R.string.msg_cannot_open),
    PLAYBACK_FAILED(R.string.msg_playback_failed),
    INSTALL_PERMISSION(R.string.msg_install_permission),
    INSTALL_BUSY(R.string.msg_install_busy),
    INSTALL_NOT_STARTED(R.string.msg_install_not_started),
    INSTALL_CONFIRM(R.string.msg_install_confirm),
    INSTALL_NO_SCREEN(R.string.msg_install_no_screen),
    INSTALLED(R.string.msg_installed),
    INSTALL_CANCELED(R.string.msg_install_canceled),
    INSTALL_BLOCKED(R.string.msg_install_blocked),
    INSTALL_CONFLICT(R.string.msg_install_conflict),
    INSTALL_INCOMPATIBLE(R.string.msg_install_incompatible),
    INSTALL_INVALID(R.string.msg_install_invalid),
    INSTALL_NO_SPACE(R.string.msg_install_no_space),
    INSTALL_FAILED(R.string.msg_install_failed);

    val code: String get() = name.lowercase()

    fun text(context: Context, argument: String = ""): String = context.getString(textId, argument)

    /** Adds this message to [json], with its text under [textKey]. */
    fun writeTo(json: JSONObject, context: Context, textKey: String, argument: String = ""): JSONObject =
        json.put(textKey, text(context, argument)).put("code", code).put("argument", argument)

    companion object {
        /** Returns the message in this device's language, or the sender's text if the code is new. */
        fun read(context: Context, json: JSONObject, textKey: String): String {
            val code = json.optString("code")
            val known = entries.firstOrNull { it.code == code } ?: return json.optString(textKey)
            return known.text(context, json.optString("argument"))
        }
    }
}
