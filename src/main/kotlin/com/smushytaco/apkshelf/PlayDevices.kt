package com.smushytaco.apkshelf

import com.aurora.gplayapi.device.DeviceRegistry
import javafx.scene.control.Button

internal data class PlayDevice(val id: String, val name: String) {
    override fun toString() = "$name ($id)"
}

// Prefer Aurora's own display names, normalizing model codes and missing brands.
private val friendlyNames = mapOf(
    "bravia_vu2" to "Sony BRAVIA VU2",
    "sm_s25u" to "Samsung Galaxy S25 Ultra",
    "nothing_p1" to "Nothing Phone (1)",
    "op_8_pro" to "OnePlus 8 Pro",
    "oppo_r17" to "OPPO R17",
    "rm_7" to "Xiaomi Redmi 7",
    "rm_note_12_4g" to "Xiaomi Redmi Note 12 4G",
    "sm_a13_5g" to "Samsung Galaxy A13 5G",
    "sm_f34_5g" to "Samsung Galaxy F34 5G",
    "sm_j5_prime" to "Samsung Galaxy J5 Prime",
    "sm_s20_plus" to "Samsung Galaxy S20+",
    "xp_5_dual" to "Sony Xperia 5 Dual",
    "poco_f1" to "POCO F1"
)

internal val playDevices = DeviceRegistry.available().map {
    PlayDevice(it.id, friendlyNames[it.id] ?: it.name.ifBlank { it.id })
}.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })

internal fun playDevice(id: String) = playDevices.first { it.id == id }

private val separators = Regex("[\\s_-]+")

internal fun <T : Any> searchDevices(items: List<T>, query: String): List<T> {
    val terms = query.trim().split(separators).filter { it.isNotEmpty() }
    if (terms.isEmpty()) return items
    return items.filter { device ->
        val display = device.toString()
        terms.all { display.contains(it, ignoreCase = true) }
    }
}

internal fun <T : Any> deviceDropdown(
    controlId: String, initial: T, devices: List<T>, choose: Button.(T) -> Unit
) = searchDropdown(
    controlId, tr("play.googlePlayDevice"), "device", tr("play.searchByDeviceNameOr"),
    { searchDevices(devices, it) }, choose
).apply {
    text = initial.toString()
    prefWidth = 365.0
}
