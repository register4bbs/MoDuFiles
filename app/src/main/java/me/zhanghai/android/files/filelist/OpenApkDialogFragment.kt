/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.app.Dialog
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.appcompat.app.AppCompatDialogFragment
import androidx.core.content.pm.PackageInfoCompat
import androidx.fragment.app.Fragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.parcelize.Parcelize
import me.zhanghai.android.files.R
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.file.asFileSize
import me.zhanghai.android.files.file.formatHumanReadable
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.util.ParcelableArgs
import me.zhanghai.android.files.util.args
import me.zhanghai.android.files.util.putArgs
import me.zhanghai.android.files.util.show

class OpenApkDialogFragment : AppCompatDialogFragment() {
    private val args by args<Args>()

    private val listener: Listener
        get() = requireParentFragment() as Listener

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val builder = MaterialAlertDialogBuilder(requireContext(), theme)
            .setTitle(R.string.file_open_apk_title)
            .setMessage(buildMessage())
            .setPositiveButton(R.string.install) { _, _ -> listener.installApk(args.file) }
            // While semantically incorrect, this places the two most expected actions side by side.
            .setNegativeButton(R.string.view) { _, _ -> listener.viewApk(args.file) }
            .setNeutralButton(android.R.string.cancel, null)
        return builder.create()
    }

    /**
     * MoDoFiles change (derived from MoDuFTP/MoDuBox): show the APK's app name, version, size and
     * package name before installing, and compare the version against the one already installed.
     */
    private fun buildMessage(): CharSequence {
        val context = requireContext()
        val path = args.file.path
        if (!path.isLinuxPath) {
            return context.getString(R.string.file_open_apk_message)
        }
        val packageManager = context.packageManager
        val packageArchiveInfo: PackageInfo = try {
            packageManager.getPackageArchiveInfo(path.toFile().absolutePath, 0)
                ?: return context.getString(R.string.file_open_apk_message)
        } catch (e: Exception) {
            e.printStackTrace()
            return context.getString(R.string.file_open_apk_message)
        }
        val applicationInfo = packageArchiveInfo.applicationInfo ?: run {
            return context.getString(R.string.file_open_apk_message)
        }
        applicationInfo.sourceDir = path.toFile().absolutePath
        val label = try {
            applicationInfo.loadLabel(packageManager).toString()
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
        val installedPackageInfo: PackageInfo? = try {
            packageManager.getPackageInfo(packageArchiveInfo.packageName, 0)
        } catch (e: PackageManager.NameNotFoundException) {
            null
        }
        val builder = StringBuilder()
            .append(getString(R.string.file_open_apk_info_name_format, label ?: args.file.name))
            .append('\n')
            .append(
                getString(
                    R.string.file_open_apk_info_version_format,
                    packageArchiveInfo.versionName ?: "?",
                    PackageInfoCompat.getLongVersionCode(packageArchiveInfo)
                )
            )
            .append('\n')
            .append(
                getString(
                    R.string.file_open_apk_info_size_format,
                    args.file.attributes.size().asFileSize().formatHumanReadable(context)
                )
            )
            .append('\n')
            .append(
                getString(
                    R.string.file_open_apk_info_package_format, packageArchiveInfo.packageName
                )
            )
        if (installedPackageInfo != null) {
            builder.append('\n').append(
                getString(
                    R.string.file_open_apk_info_installed_version_format,
                    installedPackageInfo.versionName ?: "?",
                    PackageInfoCompat.getLongVersionCode(installedPackageInfo)
                )
            )
            when {
                PackageInfoCompat.getLongVersionCode(installedPackageInfo) > PackageInfoCompat.getLongVersionCode(packageArchiveInfo) ->
                    builder.append('\n')
                        .append(getString(R.string.file_open_apk_version_lower_warning))
                PackageInfoCompat.getLongVersionCode(installedPackageInfo) == PackageInfoCompat.getLongVersionCode(packageArchiveInfo) ->
                    builder.append('\n').append(getString(R.string.file_open_apk_version_same))
            }
        }
        return builder.toString()
    }

    companion object {
        fun show(file: FileItem, fragment: Fragment) {
            OpenApkDialogFragment().putArgs(Args(file)).show(fragment)
        }
    }

    @Parcelize
    class Args(val file: FileItem) : ParcelableArgs

    interface Listener {
        fun installApk(file: FileItem)
        fun viewApk(file: FileItem)
    }
}
