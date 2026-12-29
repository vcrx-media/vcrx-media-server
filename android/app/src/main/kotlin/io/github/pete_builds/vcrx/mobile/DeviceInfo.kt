package io.github.pete_builds.vcrx.mobile

import android.content.Context
import io.github.pete_builds.vcrx.data.SettingsStore
import io.github.pete_builds.vcrx.data.describeDevice
import io.github.pete_builds.vcrx.net.Device

/** What the phone app says it is when it signs in. */
object DeviceInfo {
    fun device(context: Context, settings: SettingsStore): Device =
        describeDevice(context, settings, platform = "android", client = "vcrx-android", clientVersion = BuildConfig.VERSION_NAME, unnamed = "Android")
}
