/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.navigation

import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import androidx.annotation.DrawableRes
import java8.nio.file.Path
import me.zhanghai.android.files.compat.getDrawableCompat

abstract class NavigationItem {
    abstract val id: Long

    fun getIcon(context: Context): Drawable = context.getDrawableCompat(iconRes!!)

    @get:DrawableRes
    protected abstract val iconRes: Int?

    abstract fun getTitle(context: Context): String

    open fun getSubtitle(context: Context): String? = null

    open fun isChecked(listener: Listener): Boolean = false

    /**
     * Whether the item is currently connected (e.g. a remote server with a live connection).
     * A green dot is shown in the navigation list when this returns true.
     */
    /**
     * Whether this drawer entry points at exactly [path] (MoDuFiles). Only opened-directory
     * entries answer true so that the current directory can be highlighted in the list.
     */
    open fun isSameDirectory(path: Path): Boolean = false

    open fun isConnected(): Boolean = false

    /** The overflow (three dots) menu actions for this item; empty means no overflow menu. */
    open val overflowActions: List<OverflowAction>
        get() = emptyList()

    open fun onOverflowAction(action: OverflowAction, listener: Listener) {}

    abstract fun onClick(listener: Listener)

    open fun onLongClick(listener: Listener): Boolean = false

    enum class OverflowAction {
        DISCONNECT,
        DIAGNOSE,
        CLOSE
    }

    interface Listener {
        val currentPath: Path
        fun navigateTo(path: Path)
        fun navigateToRoot(path: Path)
        fun launchIntent(intent: Intent)
        fun closeNavigationDrawer()

        /** Shows a modal message dialog (used by connection diagnostics etc.). */
        fun showDialog(title: CharSequence, message: CharSequence) {}

        /** Exits the app: stops transfers, disconnects servers and removes the task. */
        fun exitApp() {}
    }
}
