/*
 * Copyright (c) 2026 register4bbs
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import androidx.appcompat.app.AppCompatDialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import me.zhanghai.android.files.R
import me.zhanghai.android.files.settings.Settings as AppSettings
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.startActivitySafe

/**
 * MoDuFiles: first-run guide pointing at the two permissions Android does not hand out by
 * itself - all files access, and (on some devices) permission to read the installed app list.
 * Shown once when the app is opened for the first time.
 */
class PermissionGuideDialogFragment : AppCompatDialogFragment() {

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val context = requireContext()
        val allFilesGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            context.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        }
        val message = buildString {
            append(getString(R.string.permission_guide_message))
            if (allFilesGranted) {
                append("\n\n").append(getString(R.string.permission_guide_all_files_granted))
            }
        }
        return MaterialAlertDialogBuilder(context, theme)
            .setTitle(R.string.permission_guide_title)
            .setMessage(message)
            .setNegativeButton(R.string.permission_guide_all_files) { _, _ ->
                requestAllFilesAccess(context)
            }
            .setNeutralButton(R.string.permission_guide_app_list) { _, _ ->
                requestAppListAccess(context)
            }
            .setPositiveButton(R.string.permission_guide_skip, null)
            .create()
    }

    override fun onStop() {
        super.onStop()

        // Asked once; the same screens stay reachable from the settings afterwards.
        AppSettings.FIRST_RUN_GUIDED.putValue(true)
    }

    private fun requestAllFilesAccess(context: Context) {
        val listener: Listener? = parentFragment as? Listener
        if (listener != null) {
            listener.requestAllFilesAccessInSettings()
            return
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                context.startActivitySafe(
                    Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                )
            } else {
                startAppDetailsSettings(context)
            }
        } catch (e: ActivityNotFoundException) {
            e.printStackTrace()
            startAppDetailsSettings(context)
        }
    }

    private fun requestAppListAccess(context: Context) {
        context.showToast(R.string.permission_guide_app_list_hint)
        startAppDetailsSettings(context)
    }

    private fun startAppDetailsSettings(context: Context) {
        try {
            context.startActivitySafe(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", context.packageName, null)
                )
            )
        } catch (e: ActivityNotFoundException) {
            e.printStackTrace()
        }
    }

    interface Listener {
        fun requestAllFilesAccessInSettings()
    }

    companion object {
        fun show(fragment: androidx.fragment.app.Fragment, tag: String) {
            PermissionGuideDialogFragment().show(
                fragment.childFragmentManager, tag
            )
        }
    }
}
