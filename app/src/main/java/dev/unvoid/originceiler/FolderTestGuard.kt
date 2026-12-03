package dev.unvoid.originceiler

// Kept from the side-by-side folder-test build. applicationId is back to the production id, so
// this is now false and every automatic root action (settings cleanup, force-stops, boot/update
// restores) runs again. The flag stays so a test build can still be produced by changing
// applicationId alone.
val isFolderTestBuild: Boolean = BuildConfig.APPLICATION_ID != "dev.unvoid.originceiler"
