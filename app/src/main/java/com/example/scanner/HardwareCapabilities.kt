package com.example.scanner

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import com.google.ar.core.ArCoreApk

import android.content.Intent
import android.os.Build

data class SensorReadiness(
    val hasRearCamera: Boolean = false,
    val hasHardwareDepth: Boolean = false,
    val hasArCoreSupport: Boolean = false,
    val hasRotationVector: Boolean = false,
    val hasGyroscope: Boolean = false,
    val activeTierLabel: String = "Checking Sensors...",
    val activeTierDetail: String = ""
)

object HardwareCapabilities {

    private const val ARCORE_PACKAGE = "com.google.ar.core"
    private const val PLAY_STORE_PACKAGE = "com.android.vending"
    private const val PLAY_INSTALL_SERVICE_ACTION = "com.google.android.play.core.install.BIND_INSTALL_SERVICE"

    fun isArCoreApkInstalled(context: Context): Boolean {
        return try {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(ARCORE_PACKAGE, 0)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun canInvokePlayStoreArInstall(context: Context): Boolean {
        if (isEmulatorEnvironment()) return false
        return try {
            val pm = context.packageManager
            val appInfo = pm.getApplicationInfo(PLAY_STORE_PACKAGE, 0)
            if (!appInfo.enabled) return false
            val intent = Intent(PLAY_INSTALL_SERVICE_ACTION).setPackage(PLAY_STORE_PACKAGE)
            @Suppress("DEPRECATION")
            val resolved = pm.queryIntentServices(intent, 0)
            resolved.isNotEmpty()
        } catch (_: Throwable) {
            false
        }
    }

    private fun isEmulatorEnvironment(): Boolean {
        val fp = Build.FINGERPRINT.lowercase()
        val model = Build.MODEL.lowercase()
        val prod = Build.PRODUCT.lowercase()
        val brand = Build.BRAND.lowercase()
        val device = Build.DEVICE.lowercase()
        return fp.startsWith("generic") ||
            fp.startsWith("unknown") ||
            fp.contains("emulator") ||
            model.contains("google_sdk") ||
            model.contains("emulator") ||
            model.contains("android sdk built for") ||
            prod.contains("sdk_gphone") ||
            prod.contains("emulator") ||
            prod.contains("vbox") ||
            (brand.startsWith("generic") && device.startsWith("generic"))
    }

    fun probe(context: Context): SensorReadiness {
        var hasRearCamera = false
        var hasDepth = false

        try {
            val camMgr = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            if (camMgr != null) {
                for (id in camMgr.cameraIdList) {
                    val chars = camMgr.getCameraCharacteristics(id)
                    val facing = chars.get(CameraCharacteristics.LENS_FACING)
                    if (facing == CameraCharacteristics.LENS_FACING_BACK || camMgr.cameraIdList.size == 1) {
                        hasRearCamera = true
                        val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
                        if (caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_DEPTH_OUTPUT)) {
                            hasDepth = true
                        }
                    }
                }
            }
        } catch (_: Exception) {
            // Gracefully handle restricted camera access before permission
        }

        val arInstalled = isArCoreApkInstalled(context)
        val hasArCore = if (arInstalled || canInvokePlayStoreArInstall(context)) {
            try {
                val availability = ArCoreApk.getInstance().checkAvailability(context)
                availability.isSupported || (arInstalled && availability.isTransient)
            } catch (_: Throwable) {
                false
            }
        } else {
            false
        }

        val sensorMgr = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val hasRotation = sensorMgr?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) != null ||
            sensorMgr?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR) != null
        val hasGyro = sensorMgr?.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null

        val (tierLabel, tierDetail) = when {
            hasDepth && hasArCore -> "ToF LiDAR + ARCore Depth" to "Hardware DEPTH16 & 6-DoF SLAM ready"
            hasDepth -> "Hardware ToF Depth" to "Camera2 DEPTH16 + 6-DoF IMU ready"
            hasArCore && hasRearCamera -> "ARCore Depth-from-Motion" to "CameraX RGB + IMU + ARCore ready"
            hasRearCamera && hasRotation -> "CameraX + 6-DoF IMU Sweep" to "Photometric depth sweep & corner raycast"
            hasRearCamera -> "CameraX Spatial Sweep" to "Visual feature sweep & corner anchor mode"
            else -> "IMU Corner Raycast Mode" to "Manual architectural anchor capture"
        }

        return SensorReadiness(
            hasRearCamera = hasRearCamera,
            hasHardwareDepth = hasDepth,
            hasArCoreSupport = hasArCore,
            hasRotationVector = hasRotation,
            hasGyroscope = hasGyro,
            activeTierLabel = tierLabel,
            activeTierDetail = tierDetail
        )
    }
}
