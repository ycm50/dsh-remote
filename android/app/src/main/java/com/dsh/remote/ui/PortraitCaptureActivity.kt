package com.dsh.remote.ui

import com.dsh.remote.R
import com.journeyapps.barcodescanner.CaptureActivity
import com.journeyapps.barcodescanner.DecoratedBarcodeView

/**
 * 竖屏扫码界面：黑色背景 + 居中的 260dp 取景小框（相机预览与扫码区域都限制在这个小框里）。
 * 复用 zxing-android-embedded 的 CaptureActivity 生命周期，只是替换布局。
 */
class PortraitCaptureActivity : CaptureActivity() {
    override fun initializeContent(): DecoratedBarcodeView {
        setContentView(R.layout.activity_scan)
        return findViewById(R.id.zxing_barcode_scanner)
    }
}
