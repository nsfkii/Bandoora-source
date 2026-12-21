package com.example.bandoora

/** Network availability is not authorization; only a successful server role check grants access. */
object AdminAccessPolicy {
    enum class Decision { ALLOW, RETRY, DENY }
    fun decide(sessionPresent: Boolean, verifiedRole: String?, transientFailure: Boolean): Decision = when {
        transientFailure -> Decision.RETRY
        !sessionPresent -> Decision.DENY
        verifiedRole != "ADMIN" -> Decision.DENY
        else -> Decision.ALLOW
    }
    fun mayExposePrivilegedData(decision: Decision): Boolean = decision == Decision.ALLOW
    fun retainEncryptedSession(decision: Decision): Boolean = decision == Decision.RETRY
}
