package com.maxspeech.android.data

/** Every extra setting: its stored key and allowed values, default first. Stored as text, see [SettingsRepository.setOpt]. */
enum class Opt(val key: String, vararg val values: String) {
    AutoTheme("auto_theme", "off", "on"),
    Accent("accent", "cyan", "blue", "violet", "green", "pink", "amber"),
    TextSize("text_size", "normal", "small", "large", "xlarge"),
    PageMotion("page_motion", "on", "off"),
    IconMotion("icon_motion", "on", "off"),

    StartPage("start_page", "home", "scratchpad", "insights", "style"),
    TimeFormat("time_format", "auto", "12", "24"),
    AutoSlides("auto_slides", "on", "off"),
    AutoUpdate("auto_update", "on", "off"),

    /** Seconds of quiet after speech before the recording ends by itself. */
    SilenceStop("silence_stop", "off", "3", "5", "10"),
    /** Minutes; "plan" is the plan's own limit. */
    TakeLimit("take_limit", "plan", "1", "2", "5"),
    VoiceCommands("voice_commands", "on", "off"),
    FinalPeriod("final_period", "on", "off"),
    AfterSpace("after_space", "off", "on"),
    AlsoCopy("also_copy", "off", "on"),

    OfflineAuto("offline_auto", "on", "off"),
    WifiOnly("wifi_only", "on", "off"),

    /** Minutes the mic stays hidden after it is dragged onto the X. */
    Snooze("snooze", "10", "30", "60"),
    HapticStrength("haptic_strength", "light", "medium", "strong"),
    SoundWhen("sound_when", "both", "start", "stop"),

    SaveHistory("save_history", "on", "off"),
    /** Days a dictation stays on this phone. */
    KeepHistory("keep_history", "forever", "7", "30", "90"),
    KeepAudio("keep_audio", "on", "off"),
    SyncHistory("sync_history", "on", "off"),
    BlockShots("block_shots", "off", "on"),
    ;

    val default: String get() = values.first()
}
