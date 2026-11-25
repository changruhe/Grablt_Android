package com.changruhe.grabit.ui

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View

/** 线性马达震动反馈：主操作强反馈，次要操作轻反馈 */
object Haptics {
    fun medium(view: View) {
        view.performHapticFeedback(
            if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM
            else HapticFeedbackConstants.VIRTUAL_KEY
        )
    }

    fun light(view: View) {
        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }
}
