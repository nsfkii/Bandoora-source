package com.example.bandoora

import android.content.Context
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.util.Log

sealed class UserLocationResult {
    data class Available(val location: Location) : UserLocationResult()
    data class Unavailable(val reason: Reason) : UserLocationResult()

    enum class Reason {
        PERMISSION_REVOKED,
        SERVICES_DISABLED,
        NO_PROVIDER,
        TIMEOUT,
        FIX_UNAVAILABLE
    }
}

/** Foreground, one-shot location access. Coordinates are kept only in the callback result. */
class UserLocationProvider(context: Context) {

    class RequestHandle internal constructor(private val cancelRequest: () -> Unit) {
        fun cancel() = cancelRequest()
    }

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val locationManager =
        appContext.getSystemService(LocationManager::class.java)

    fun requestCurrentLocation(
        preferPrecise: Boolean,
        onResult: (UserLocationResult) -> Unit
    ): RequestHandle {
        val providerSignals = mutableListOf<CancellationSignal>()
        var finished = false
        var pendingProviders = 0

        lateinit var timeout: Runnable

        fun complete(result: UserLocationResult, notify: Boolean = true) {
            if (finished) return
            finished = true
            mainHandler.removeCallbacks(timeout)
            providerSignals.forEach(CancellationSignal::cancel)
            if (notify) mainHandler.post { onResult(result) }
        }

        val timeoutRunnable = Runnable {
            if (BuildConfig.DEBUG) Log.d(TAG, "Location request timed out")
            complete(UserLocationResult.Unavailable(UserLocationResult.Reason.TIMEOUT))
        }
        timeout = timeoutRunnable

        val handle = RequestHandle {
            if (!finished) {
                finished = true
                mainHandler.removeCallbacks(timeoutRunnable)
                providerSignals.forEach(CancellationSignal::cancel)
                if (BuildConfig.DEBUG) Log.d(TAG, "Location request cancelled")
            }
        }

        try {
            if (locationManager == null) {
                complete(
                    UserLocationResult.Unavailable(UserLocationResult.Reason.NO_PROVIDER)
                )
            } else if (!locationManager.isLocationEnabled) {
                complete(
                    UserLocationResult.Unavailable(
                        UserLocationResult.Reason.SERVICES_DISABLED
                    )
                )
            } else {
                val enabledProviders = locationManager.getProviders(true).toSet()
                val preferenceOrder = if (preferPrecise) {
                    listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
                } else {
                    listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
                }
                val providers = preferenceOrder.filter { it in enabledProviders }

                if (providers.isEmpty()) {
                    complete(
                        UserLocationResult.Unavailable(UserLocationResult.Reason.NO_PROVIDER)
                    )
                } else {
                    if (BuildConfig.DEBUG) Log.d(TAG, "Location request started; enabled providers=$providers")
                    mainHandler.postDelayed(timeoutRunnable, LOCATION_TIMEOUT_MS)
                    pendingProviders = providers.size
                    providers.forEach { provider ->
                        if (finished) return@forEach
                        val signal = CancellationSignal()
                        providerSignals += signal
                        try {
                            locationManager.getCurrentLocation(
                                provider,
                                signal,
                                appContext.mainExecutor
                            ) { location ->
                                if (finished) return@getCurrentLocation
                                val valid = location != null && hasValidCoordinates(location)
                                if (BuildConfig.DEBUG) Log.d(TAG, "Location callback received; provider=$provider valid=$valid")
                                if (valid) {
                                    complete(UserLocationResult.Available(location!!))
                                } else {
                                    pendingProviders--
                                    if (pendingProviders == 0) {
                                        complete(
                                            UserLocationResult.Unavailable(
                                                UserLocationResult.Reason.FIX_UNAVAILABLE
                                            )
                                        )
                                    }
                                }
                            }
                        } catch (_: SecurityException) {
                            complete(
                                UserLocationResult.Unavailable(
                                    UserLocationResult.Reason.PERMISSION_REVOKED
                                )
                            )
                        } catch (exception: Exception) {
                            if (BuildConfig.DEBUG) Log.d(TAG, "Provider request failed; provider=$provider", exception)
                            pendingProviders--
                            if (pendingProviders == 0) {
                                complete(
                                    UserLocationResult.Unavailable(
                                        UserLocationResult.Reason.FIX_UNAVAILABLE
                                    )
                                )
                            }
                        }
                    }
                }
            }
        } catch (_: SecurityException) {
            complete(
                UserLocationResult.Unavailable(
                    UserLocationResult.Reason.PERMISSION_REVOKED
                )
            )
        } catch (_: Exception) {
            complete(
                UserLocationResult.Unavailable(UserLocationResult.Reason.FIX_UNAVAILABLE)
            )
        }

        return handle
    }

    /** Reverse geocoding is best-effort; callers should keep the coordinate result without a label. */
    fun reverseGeocode(location: Location, onAreaName: (String?) -> Unit) {
        if (!hasValidCoordinates(location) || !Geocoder.isPresent()) {
            mainHandler.post { onAreaName(null) }
            return
        }

        try {
            Geocoder(appContext, java.util.Locale.forLanguageTag("id-ID")).getFromLocation(
                location.latitude,
                location.longitude,
                1,
                object : Geocoder.GeocodeListener {
                    override fun onGeocode(addresses: MutableList<Address>) {
                        val areaName = addresses.firstOrNull()?.let(::getAreaName)
                        mainHandler.post { onAreaName(areaName) }
                    }

                    override fun onError(errorMessage: String?) {
                        mainHandler.post { onAreaName(null) }
                    }
                }
            )
        } catch (_: Exception) {
            mainHandler.post { onAreaName(null) }
        }
    }

    private fun getAreaName(address: Address): String? {
        return sequenceOf(
            address.subAdminArea,
            address.locality,
            address.adminArea
        ).firstOrNull { !it.isNullOrBlank() }
            ?.trim()
    }

    private fun hasValidCoordinates(location: Location): Boolean {
        return location.latitude >= -90.0 && location.latitude <= 90.0 &&
            location.longitude >= -180.0 && location.longitude <= 180.0
    }

    private companion object {
        const val TAG = "BandooraLocation"
        const val LOCATION_TIMEOUT_MS = 30_000L
    }
}
