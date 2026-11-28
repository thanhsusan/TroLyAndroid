package vn.asis.core.brain

import vn.asis.core.common.ChatTurn
import vn.asis.core.common.MemberProfile

data class ConversationContext(
    val profile: MemberProfile,
    val history: List<ChatTurn>,
    val memoryNotes: List<String> = emptyList(),
    val summary: String? = null,
    val extraPromptRules: String? = null
)

enum class LlmErrorKind {
    NO_KEY,
    NETWORK,
    AUTH,
    RATE_LIMIT,
    BLOCKED,
    SERVER,
    UNKNOWN
}

sealed interface LlmReply {
    data class Text(val text: String) : LlmReply
    data class Error(val kind: LlmErrorKind, val message: String) : LlmReply
}

data class AssistantToolParam(
    val name: String,
    val type: String,
    val description: String,
    val required: Boolean = true
)

data class AssistantToolDeclaration(
    val name: String,
    val description: String,
    val parameters: List<AssistantToolParam> = emptyList()
)

data class AssistantToolCall(
    val name: String,
    val args: Map<String, String>
)

typealias ToolExecutor = suspend (AssistantToolCall) -> String

interface LlmProvider {
    suspend fun reply(context: ConversationContext, userText: String): LlmReply
}
