package com.smartchanting.tab.remote

data class RemoteCommandOutcome(
    val ok: Boolean,
    val reason: String? = null
)