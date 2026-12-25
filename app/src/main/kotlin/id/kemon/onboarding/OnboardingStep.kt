package id.kemon.onboarding

/** The three A1 steps (UX-SPEC A1, SPEC section 11): install, connect, use. */
enum class OnboardingStep {
    Install,
    Connect,
    Use,
    ;

    val isLast: Boolean get() = next() == null

    val isFirst: Boolean get() = ordinal == 0

    fun next(): OnboardingStep? = entries.getOrNull(ordinal + 1)

    fun previous(): OnboardingStep? = entries.getOrNull(ordinal - 1)

    companion object {
        fun fromName(name: String?): OnboardingStep =
            entries.firstOrNull { it.name == name } ?: Install
    }
}
