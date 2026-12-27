package com.passiondrive.app.telemetry

/**
 * Lightweight uncaught exception hook that persists a redacted fatal crash summary
 * to local storage and immediately chains to Android's default handler.
 */
class PassionCrashHandler(
    private val telemetryClient: TelemetryClient,
    private val previousHandler: Thread.UncaughtExceptionHandler?
) : Thread.UncaughtExceptionHandler {

    override fun uncaughtException(thread: Thread, throwable: Throwable) {
        try {
            telemetryClient.recordPendingFatalCrash(
                throwable = throwable,
                screen = "thread:${thread.name}"
            )
        } catch (_: Throwable) {
            // Never interfere with default crash handling.
        } finally {
            previousHandler?.uncaughtException(thread, throwable)
        }
    }

    companion object {
        fun install(telemetryClient: TelemetryClient) {
            val current = Thread.getDefaultUncaughtExceptionHandler()
            if (current is PassionCrashHandler) return
            Thread.setDefaultUncaughtExceptionHandler(PassionCrashHandler(telemetryClient, current))
        }
    }
}
