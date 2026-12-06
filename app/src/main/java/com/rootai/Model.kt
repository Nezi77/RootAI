package com.rootai

import androidx.compose.runtime.Immutable

@Immutable sealed interface Chat { val id: Long }
@Immutable data class UserMsg(override val id: Long, val text: String) : Chat
@Immutable data class AiMsg(override val id: Long, val text: String) : Chat
@Immutable data class ToolMsg(
    override val id: Long, val callId: String, val name: String, val summary: String,
    val risk: String, val status: String, val output: String
) : Chat

@Immutable data class ConfirmReq(val id: String, val name: String, val summary: String, val risk: String)

@Immutable sealed interface IslandState {
    val kind: Int
    data object Idle : IslandState { override val kind = 0 }
    data class Working(val text: String) : IslandState { override val kind = 1 }
    data class Confirm(val req: ConfirmReq) : IslandState { override val kind = 2 }
    data class Error(val text: String) : IslandState { override val kind = 3 }
}

sealed interface Gate {
    data object Checking : Gate
    data object Starting : Gate
    data object Ready : Gate
    data class Failed(val kind: Kind, val detail: String = "") : Gate
}

@Immutable data class ModUi(
    val id: String, val name: String, val version: String, val author: String,
    val desc: String, val enabled: Boolean, val removing: Boolean
)
@Immutable data class GenFile(val path: String, val content: String)
@Immutable data class GenModule(
    val id: String, val name: String, val description: String, val notes: String,
    val files: List<GenFile>, val warnings: List<String>
)
