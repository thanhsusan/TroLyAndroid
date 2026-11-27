package vn.asis.core.common

enum class Expression {
    NORMAL,
    BLINK,
    HAPPY,
    LISTENING,
    THINKING,
    SPEAKING,
    SLEEPY,
    SAD,
    REMINDING
}

enum class AssistantState {
    INACTIVE,
    IDLE,
    LISTENING,
    THINKING,
    SPEAKING,
    ERROR
}

enum class AppMode {
    CHILD,
    ADULT,
    GUEST
}

data class MemberProfile(
    val id: Long = 0L,
    val name: String,
    val honorific: String,
    val assistantSelfPronoun: String,
    val mode: AppMode
)

data class ChatTurn(
    val role: Role,
    val text: String
) {
    enum class Role {
        USER,
        MODEL
    }
}
