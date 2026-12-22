package io.personal.gallery.data

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat



object Permissions {
    fun requestList(): Array<String> = when {
        Build.VERSION.SDK_INT >= 34 -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
            Manifest.permission.ACCESS_MEDIA_LOCATION,
        )
        Build.VERSION.SDK_INT >= 33 -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.ACCESS_MEDIA_LOCATION,
        )
        else -> arrayOf(
            Manifest.permission.READ_EXTERNAL_STORAGE,
            Manifest.permission.ACCESS_MEDIA_LOCATION,
        )
    }

    fun current(context: Context): MediaAccess {
        fun granted(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED
        val api = Build.VERSION.SDK_INT
        return MediaAccess.fromGrants(
            api = api,
            legacy = api < 33 && granted(Manifest.permission.READ_EXTERNAL_STORAGE),
            images = api >= 33 && granted(Manifest.permission.READ_MEDIA_IMAGES),
            videos = api >= 33 && granted(Manifest.permission.READ_MEDIA_VIDEO),
            selected = api >= 34 && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED),
        )
    }

    fun hasLocationAccess(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_MEDIA_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    /** После отказа: можно ли ещё показать системный диалог или нужно вести в настройки. */
    fun canAskAgain(activity: Activity): Boolean =
        requestList().any { activity.shouldShowRequestPermissionRationale(it) }
}
