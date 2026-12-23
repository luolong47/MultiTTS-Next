package com.multitts.next.engine

internal fun TtsRuntimeHub.buildPlaybackPlan(
    runtime: TtsRuntimeHub.RuntimeSnapshot,
    rawText: String,
    explicitVoice: String?,
    speedOverride: Float? = null,
    pitchOverride: Float? = null,
    volumeOverride: Float? = null,
    strictExplicitVoice: Boolean = false
) = buildRoutedPlaybackPlan(runtime, rawText, explicitVoice, speedOverride, pitchOverride,
    volumeOverride, strictExplicitVoice = strictExplicitVoice, session = RoleRouter.Session()).plan
