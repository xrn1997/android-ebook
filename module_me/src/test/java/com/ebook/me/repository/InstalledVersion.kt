package com.ebook.me.repository

import android.app.Application
import android.content.pm.PackageInfo
import androidx.test.core.app.ApplicationProvider
import org.robolectric.Shadows.shadowOf

internal fun installCurrentVersion(name: String): Application {
    val app = ApplicationProvider.getApplicationContext<Application>()
    shadowOf(app.packageManager).installPackage(PackageInfo().apply {
        packageName = app.packageName
        versionName = name
    })
    return app
}
