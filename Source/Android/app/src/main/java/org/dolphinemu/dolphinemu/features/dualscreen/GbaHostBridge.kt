// SPDX-License-Identifier: GPL-2.0-or-later

package org.dolphinemu.dolphinemu.features.dualscreen

import android.os.Handler
import android.os.Looper
import androidx.annotation.Keep
import java.util.concurrent.CopyOnWriteArraySet

object GbaHostBridge {
    private data class Frame(
        val deviceNumber: Int,
        val width: Int,
        val height: Int,
        val pixels: IntArray
    )

    data class CoreInfo(
        val deviceNumber: Int,
        val width: Int,
        val height: Int,
        val isGba: Boolean,
        val hasRom: Boolean,
        val title: String
    )

    interface Listener {
        fun onGbaGameChanged(info: CoreInfo) {}
        fun onGbaVisibleDeviceChanged(deviceNumber: Int, info: CoreInfo?) {}
        fun onGbaFrame(deviceNumber: Int, width: Int, height: Int, pixels: IntArray) {}
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val infos = arrayOfNulls<CoreInfo>(DEVICE_COUNT)

    private val listeners = CopyOnWriteArraySet<Listener>()
    private val frameLock = Any()
    private val pendingFrames = arrayOfNulls<Frame>(DEVICE_COUNT)
    private val frameDispatchPosted = BooleanArray(DEVICE_COUNT)
    private var frameConsumerCount = 0
    private var desiredDevices: Set<Int> = emptySet()

    @Volatile
    var visibleDeviceNumber: Int = NO_DEVICE
        private set

    @JvmStatic
    external fun setVisibleDevice(deviceNumber: Int)

    @JvmStatic
    external fun setVisibleDevices(mask: Int)

    fun addListener(listener: Listener) {
        listeners.add(listener)
        // Deferred: listeners that read native settings must not run while settings are still
        // loading (crash observed via ExternalDisplayManager.start during activity init).
        mainHandler.post {
            if (listeners.contains(listener)) {
                listener.onGbaVisibleDeviceChanged(visibleDeviceNumber, getVisibleInfo())
            }
        }
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    fun setDesiredDevices(devices: Set<Int>) {
        desiredDevices = devices
        var mask = 0
        for (device in devices) {
            if (device in 0 until DEVICE_COUNT) {
                mask = mask or (1 shl device)
            }
        }
        setVisibleDevices(mask)
    }

    private fun wantsDevice(deviceNumber: Int): Boolean =
        deviceNumber == visibleDeviceNumber || deviceNumber in desiredDevices

    fun registerFrameConsumer() {
        frameConsumerCount++
        refreshVisibleDevice()
    }

    fun unregisterFrameConsumer() {
        frameConsumerCount--
        refreshVisibleDevice()
    }

    fun hasActiveCore(): Boolean =
        infos.any { it?.isGba == true || it?.hasRom == true }

    @JvmStatic
    fun infoFor(deviceNumber: Int): CoreInfo? = infos.getOrNull(deviceNumber)

    private fun getVisibleInfo(): CoreInfo? =
        if (visibleDeviceNumber in infos.indices) infos[visibleDeviceNumber] else null

    private fun refreshVisibleDevice() {
        val nextDevice = when {
            frameConsumerCount == 0 -> NO_DEVICE
            infos[GB_PLAYER_DEVICE]?.hasRom == true -> GB_PLAYER_DEVICE
            else -> LINK_DEVICE_RANGE.firstOrNull { infos[it]?.hasRom == true }
                ?: LINK_DEVICE_RANGE.firstOrNull { infos[it]?.isGba == true }
                ?: NO_DEVICE
        }

        if (nextDevice != visibleDeviceNumber) {
            visibleDeviceNumber = nextDevice
            setVisibleDevice(nextDevice)
            val info = getVisibleInfo()
            for (listener in listeners) {
                listener.onGbaVisibleDeviceChanged(nextDevice, info)
            }
        }
    }

    @Keep
    @JvmStatic
    fun onGameChanged(
        deviceNumber: Int,
        width: Int,
        height: Int,
        isGba: Boolean,
        hasRom: Boolean,
        title: String
    ) {
        mainHandler.post {
            val info = CoreInfo(deviceNumber, width, height, isGba, hasRom, title)
            infos[deviceNumber] = info
            refreshVisibleDevice()
            for (listener in listeners) {
                listener.onGbaGameChanged(info)
            }
        }
    }

    @Keep
    @JvmStatic
    fun onCoreStopped(deviceNumber: Int) {
        mainHandler.post {
            infos[deviceNumber] = null
            refreshVisibleDevice()
        }
    }

    @Keep
    @JvmStatic
    fun onFrame(deviceNumber: Int, width: Int, height: Int, pixels: IntArray) {
        if (!wantsDevice(deviceNumber)) {
            return
        }

        synchronized(frameLock) {
            pendingFrames[deviceNumber] = Frame(deviceNumber, width, height, pixels)
            if (frameDispatchPosted[deviceNumber]) {
                return
            }
            frameDispatchPosted[deviceNumber] = true
        }
        mainHandler.post { dispatchPendingFrame(deviceNumber) }
    }

    private fun dispatchPendingFrame(deviceNumber: Int) {
        val frame = synchronized(frameLock) {
            frameDispatchPosted[deviceNumber] = false
            pendingFrames[deviceNumber].also { pendingFrames[deviceNumber] = null }
        } ?: return

        if (wantsDevice(deviceNumber)) {
            for (listener in listeners) {
                listener.onGbaFrame(
                    frame.deviceNumber,
                    frame.width,
                    frame.height,
                    frame.pixels
                )
            }
        }
    }

    const val NO_DEVICE = -1
    const val GB_PLAYER_DEVICE = 4

    private const val DEVICE_COUNT = 5
    private val LINK_DEVICE_RANGE = 0..3
}
