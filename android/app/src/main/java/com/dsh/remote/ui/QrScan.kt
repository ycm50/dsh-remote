package com.dsh.remote.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

/**
 * 返回一个启动二维码扫描器的函数：参数是扫码界面的提示文案，结果是二维码原始文本。
 * 使用 zxing-android-embedded 的 CaptureActivity；首次使用会由该界面申请相机权限，取消则无回调。
 */
@Composable
internal fun rememberQrScanner(onResult: (String) -> Unit): (String) -> Unit {
    val currentOnResult by rememberUpdatedState(onResult)
    val launcher = rememberLauncherForActivityResult(ScanContract()) { result ->
        val contents = result.contents
        if (!contents.isNullOrBlank()) currentOnResult(contents)
    }
    return remember(launcher) {
        { prompt ->
            val options = ScanOptions()
                .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                .setPrompt(prompt)
                .setBeepEnabled(false)
                .setOrientationLocked(true)
                .setTorchEnabled(false)
                .setCaptureActivity(PortraitCaptureActivity::class.java)
            launcher.launch(options)
        }
    }
}