package com.passiondrive.app.platform

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.passiondrive.app.core.ServiceLocator
import com.passiondrive.app.core.model.AgentMode

/**
 * Transparent trampoline [ComponentActivity] used to request Android [MediaProjection]
 * screen-capture consent from any entry point (Main UI, Quick Settings Tile, or App Widget).
 *
 * On grant, forwards the consent result directly to [PassionDriveForegroundService.startWithProjection]
 * and finishes immediately without leaving a history entry.
 */
class MediaProjectionConsentActivity : ComponentActivity() {

    private var requestedMode: AgentMode? = null

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            Log.i(TAG, "MediaProjection consent granted")
            PassionDriveForegroundService.startWithProjection(
                context = applicationContext,
                resultCode = result.resultCode,
                data = data,
                modeOverride = requestedMode
            )
        } else {
            Log.w(TAG, "MediaProjection consent denied or cancelled (resultCode=${result.resultCode})")
            PassionDriveForegroundService.notifyProjectionDenied()
        }
        finishSilently()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ServiceLocator.init(applicationContext)

        requestedMode = intent?.getStringExtra(EXTRA_MODE_OVERRIDE)?.let { raw ->
            runCatching { AgentMode.valueOf(raw) }.getOrNull()
        }

        if (savedInstanceState == null) {
            requestScreenCaptureConsent()
        }
    }

    private fun requestScreenCaptureConsent() {
        val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE)
            as? MediaProjectionManager
        if (projectionManager == null) {
            Log.e(TAG, "MediaProjectionManager unavailable")
            PassionDriveForegroundService.notifyProjectionDenied()
            finishSilently()
            return
        }

        val captureIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            projectionManager.createScreenCaptureIntent(
                MediaProjectionConfig.createConfigForDefaultDisplay()
            )
        } else {
            projectionManager.createScreenCaptureIntent()
        }

        try {
            projectionLauncher.launch(captureIntent)
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to launch MediaProjection consent prompt", t)
            PassionDriveForegroundService.notifyProjectionDenied()
            finishSilently()
        }
    }

    private fun finishSilently() {
        finish()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    companion object {
        private const val TAG = "MediaProjectionConsent"
        const val EXTRA_MODE_OVERRIDE = "com.passiondrive.app.extra.MODE_OVERRIDE"

        fun createIntent(context: Context, modeOverride: AgentMode? = null): Intent {
            return Intent(context, MediaProjectionConsentActivity::class.java).apply {
                if (modeOverride != null) {
                    putExtra(EXTRA_MODE_OVERRIDE, modeOverride.name)
                }
                if (context !is Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
        }

        fun launch(context: Context, modeOverride: AgentMode? = null) {
            context.startActivity(createIntent(context, modeOverride))
        }
    }
}
