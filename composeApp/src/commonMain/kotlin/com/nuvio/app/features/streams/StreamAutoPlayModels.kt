package com.nuvio.app.features.streams

enum class StreamAutoPlayMode {
    MANUAL,
    // WatchParty: learns the providers this profile watches and prefers MP4 (SmartStreamSelector)
    SMART,
    FIRST_STREAM,
    REGEX_MATCH,
}

enum class StreamAutoPlaySource {
    ALL_SOURCES,
    INSTALLED_ADDONS_ONLY,
    ENABLED_PLUGINS_ONLY,
}
