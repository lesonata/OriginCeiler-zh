package dev.unvoid.originceiler

// Packaging guard for the side-by-side folder-test build (applicationId
// dev.unvoid.originceiler.foldertest). LSPosed scope synchronization runs exactly like the
// original module, but every statement it writes is filtered on this build's own package id, so it
// never re-points or extends the production module's row. What stays suppressed here are the
// automatic root actions that mutate state shared with an installed original module
// (Settings.Global migration cleanup, force-stops, boot/update feature restores for assistant /
// whisper recognition / package installer). User-initiated feature toggles are untouched.
val isFolderTestBuild: Boolean = BuildConfig.APPLICATION_ID != "dev.unvoid.originceiler"
