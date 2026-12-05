package com.pdfcustomizer.app

/**
 * Shared processing state: MainActivity writes it, the foreground service
 * reads it to keep the notification up to date. The service keeps the
 * process alive when the user leaves the app, so OCR continues in the
 * background until it finishes or the user taps Stop.
 */
object ProcessState {
    @Volatile var running: Boolean = false
    @Volatile var progress: Int = 0 // 0-100
    @Volatile var statusText: String = ""
    @Volatile var cancelRequested: Boolean = false
    @Volatile var currentBook: String = ""
    @Volatile var done: Boolean = false

    fun reset() {
        running = false
        progress = 0
        statusText = ""
        cancelRequested = false
        currentBook = ""
        done = false
    }
}
