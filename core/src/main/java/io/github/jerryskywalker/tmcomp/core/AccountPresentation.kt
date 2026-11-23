package io.github.jerryskywalker.tmcomp.core

import kotlinx.serialization.Serializable

@Serializable
data class AccountPresentation(
    val revision: Int = 0,
    val value: Map<String, ProviderAccountPresentation>? = null,
)

@Serializable
data class ProviderAccountPresentation(
    val labels: Map<String, String> = emptyMap(),
    val order: List<String> = emptyList(),
)
