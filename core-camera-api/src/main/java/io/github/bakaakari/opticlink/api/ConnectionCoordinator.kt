package io.github.bakaakari.opticlink.api

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Single-owner Wi-Fi SoftAP & active-brand coordinator.
 *
 * Android only allows one active `WifiNetworkSpecifier` SoftAP network binding at a time.
 * Switching active camera brand or claiming Wi-Fi ownership automatically releases any
 * competing brand driver's Wi-Fi session so Fujifilm PTP and Lumix CGI never collide.
 */
class ConnectionCoordinator(initialBrand: CameraBrand = CameraBrand.FUJIFILM) {
    private val drivers = LinkedHashMap<CameraBrand, CameraDriver>()
    private val lock = Any()

    private val _activeBrand = MutableStateFlow(initialBrand)
    val activeBrand: StateFlow<CameraBrand> = _activeBrand.asStateFlow()

    private val _wifiOwner = MutableStateFlow<CameraBrand?>(null)
    val wifiOwner: StateFlow<CameraBrand?> = _wifiOwner.asStateFlow()

    fun register(driver: CameraDriver) = synchronized(lock) {
        drivers[driver.brand] = driver
    }

    fun driverFor(brand: CameraBrand): CameraDriver? = synchronized(lock) {
        drivers[brand]
    }

    fun registeredBrands(): List<CameraBrand> = synchronized(lock) {
        drivers.keys.toList()
    }

    /**
     * Switches active brand in the unified UI shell.
     * If another brand currently holds an active Wi-Fi SoftAP link, releases it cleanly.
     */
    fun selectBrand(target: CameraBrand): Boolean {
        val toRelease: CameraDriver? = synchronized(lock) {
            if (_activeBrand.value == target) return false
            val previousOwner = _wifiOwner.value
            val prevDriver = if (previousOwner != null && previousOwner != target) {
                _wifiOwner.value = null
                drivers[previousOwner]
            } else {
                drivers[_activeBrand.value]?.takeIf { it.snapshot().wifiActive }
            }
            _activeBrand.value = target
            prevDriver
        }
        toRelease?.releaseWifiLink()
        return true
    }

    /**
     * Claims exclusive Wi-Fi SoftAP ownership for [brand], releasing any other driver's
     * active Wi-Fi binding first.
     */
    fun claimWifi(brand: CameraBrand) {
        val toRelease: List<CameraDriver> = synchronized(lock) {
            val others = drivers.values.filter { it.brand != brand && (it.brand == _wifiOwner.value || it.snapshot().wifiActive) }
            _wifiOwner.value = brand
            others
        }
        toRelease.forEach { it.releaseWifiLink() }
    }

    fun releaseWifi(brand: CameraBrand) = synchronized(lock) {
        if (_wifiOwner.value == brand) {
            _wifiOwner.value = null
        }
    }

    fun activeSnapshot(): CameraStatusSnapshot {
        val brand = _activeBrand.value
        return driverFor(brand)?.snapshot() ?: CameraStatusSnapshot(brand = brand)
    }

    fun disconnectAllDrivers() {
        val snapshot = synchronized(lock) {
            _wifiOwner.value = null
            drivers.values.toList()
        }
        snapshot.forEach { it.disconnectAll() }
    }
}
