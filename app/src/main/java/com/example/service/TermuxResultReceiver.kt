package com.example.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.engine.TermuxBridge

/**
 * Receives real execution results (stdout, stderr, exitCode, errMsg) from Termux RUN_COMMAND service.
 */
class TermuxResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val requestId = intent.getStringExtra(TermuxBridge.EXTRA_REQUEST_ID) ?: return
        val resultBundle = intent.getBundleExtra("result")
        val stdout = resultBundle?.getString("stdout") ?: ""
        val stderr = resultBundle?.getString("stderr") ?: ""
        val exitCode = resultBundle?.getInt("exitCode", -1) ?: -1
        val errCode = resultBundle?.getInt("err", 0) ?: 0
        val errMsg = resultBundle?.getString("errmsg") ?: ""
        TermuxBridge.deliverResult(
            requestId = requestId,
            exitCode = exitCode,
            stdout = stdout,
            stderr = stderr,
            errCode = errCode,
            errMsg = errMsg
        )
    }
}
