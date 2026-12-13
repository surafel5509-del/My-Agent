package com.myaiphone.phone.actions

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

class ActionDeps(val context: Context) {
    val pm: PackageManager get() = context.packageManager

    fun socAtLeast(version: Int): Boolean = Build.VERSION.SDK_INT >= version
}
