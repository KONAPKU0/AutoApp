package com.konpaku.autoapp

@Suppress("DEPRECATION")
internal fun AutoApp.installedVersion(pkg: String): Long = runCatching {
    packageManager.getPackageInfo(pkg,0).longVersionCode
}.getOrDefault(0L)
