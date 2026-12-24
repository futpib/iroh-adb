package io.github.futpib.iroh_adb

import android.app.Activity
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.client.android.Intents
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.journeyapps.barcodescanner.ScanOptions
import io.flutter.plugin.common.MethodChannel

class ComputerQr(private val activity: Activity) {
    private var pending: MethodChannel.Result? = null

    fun start(fromImage: Boolean, result: MethodChannel.Result) {
        if (pending != null) {
            result.error("qr", "A scan is already in progress.", null)
            return
        }
        val intent = if (fromImage) {
            Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*")
        } else {
            ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                .setPrompt("Scan the QR code from iroh-adb identity")
                .setBeepEnabled(false).setOrientationLocked(false)
                .addExtra(Intents.Scan.SHOW_MISSING_CAMERA_PERMISSION_DIALOG, false)
                .createScanIntent(activity)
        }
        pending = result
        try {
            activity.startActivityForResult(intent, if (fromImage) IMAGE else SCAN)
        } catch (error: Exception) {
            pending = null
            result.error("qr", "Could not open the ${if (fromImage) "image picker" else "scanner"}. Enter the computer ID manually.", null)
        }
    }

    fun onResult(request: Int, status: Int, data: Intent?): Boolean {
        if (request != SCAN && request != IMAGE) return false
        val result = pending ?: return true
        pending = null
        if (status != Activity.RESULT_OK) {
            if (request == SCAN && data?.getBooleanExtra(Intents.Scan.MISSING_CAMERA_PERMISSION, false) == true) {
                result.error("qr", "Camera permission denied. Open a QR image or enter the ID manually.", null)
            } else result.success(null)
        } else if (request == SCAN) {
            result.success(data?.getStringExtra(Intents.Scan.RESULT))
        } else {
            val uri = data?.data
            Thread {
                try {
                    val text = readImage(requireNotNull(uri))
                    activity.runOnUiThread { result.success(text) }
                } catch (error: Exception) {
                    activity.runOnUiThread { result.error("qr", "Could not read a QR code from this image.", null) }
                }
            }.start()
        }
        return true
    }

    private fun readImage(uri: Uri): String {
        require(uri.scheme == "content")
        val resolver = activity.contentResolver
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true; inSampleSize = 1 }
        resolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, options) }
        val side = maxOf(options.outWidth, options.outHeight)
        require(side in 1..65536)
        while (side / options.inSampleSize > 2048) options.inSampleSize *= 2
        options.inJustDecodeBounds = false
        val image = resolver.openInputStream(uri).use { requireNotNull(BitmapFactory.decodeStream(it, null, options)) }
        val width = image.width
        val height = image.height
        val pixels = IntArray(width * height)
        image.getPixels(pixels, 0, width, 0, 0, width, height)
        image.recycle()
        val source = RGBLuminanceSource(width, height, pixels)
        return QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source))).text
    }

    private companion object {
        const val SCAN = 7120
        const val IMAGE = 7121
    }
}
