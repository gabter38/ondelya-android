package com.metrolist.shared.utils

import com.metrolist.shared.BuildConfig

// Dandelya n'envoie aucun rapport de plantage.
@Suppress("UNUSED_PARAMETER")
fun isCrashReportingAvailable(appVersion: String = BuildConfig.APP_VERSION): Boolean = false
