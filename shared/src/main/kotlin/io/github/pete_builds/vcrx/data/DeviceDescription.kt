package io.github.pete_builds.vcrx.data

import android.content.Context
import android.os.Build
import android.provider.Settings
import io.github.pete_builds.vcrx.net.Device

/**
 * Who is asking, as sent with login: the server records it in activity history. Each
 * app says what it is in its own DeviceInfo. [client] is the wire value for
 * Device.client in the contract, not a display name. [unnamed] is the model shown for
 * a device that names neither its maker nor its model.
 */
fun describeDevice(context: Context, settings: SettingsStore, platform: String, client: String, clientVersion: String, unnamed: String): Device {
    val model = deviceModel(Build.MANUFACTURER, Build.MODEL, unnamed)
    val name = Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
        ?.takeIf { it.isNotBlank() } ?: model
    return Device(
        id = settings.deviceId,
        name = name,
        model = model,
        platform = platform,
        client = client,
        clientVersion = clientVersion,
    )
}

/**
 * The contract has one model field, so the manufacturer goes in front of the model
 * ("TCL 55S546"), unless the model already starts with it.
 */
fun deviceModel(manufacturer: String?, model: String?, unnamed: String): String {
    val maker = manufacturer?.trim().orEmpty()
    val product = model?.trim().orEmpty()
    return when {
        product.isEmpty() -> maker.ifEmpty { unnamed }
        maker.isEmpty() || product.startsWith(maker, ignoreCase = true) -> product
        else -> "$maker $product"
    }
}
