package id.kemon.pairing

import org.json.JSONObject

/** Newline-delimited UTF-8 JSON messages from docs/protocol/pairing.md. */
sealed class ControlMessage {
    data class Hello(val v: Int, val displayName: String, val phoneCert: String) : ControlMessage()
    data class Submit(val v: Int, val value: String) : ControlMessage()
    data class Confirm(val v: Int) : ControlMessage()
    data class Input(val v: Int, val payload: String) : ControlMessage() {
        // The payload can carry typed text (FR-07): never render it (SPEC §12).
        override fun toString(): String = "Input(v=$v, payload=<redacted>)"
    }
    /** FR-04: opens a Session by reusing an existing Paired Device; never pairs. */
    data class Resume(val v: Int) : ControlMessage()
    data class ResumeResult(
        val v: Int,
        val accepted: Boolean,
        val reason: String? = null,
        /** FR-05: identifies this Session's movement datagrams (Movement channel). */
        val epoch: Long = 0L,
    ) : ControlMessage()
    data class Heartbeat(val v: Int) : ControlMessage()
    data class HeartbeatResult(val v: Int) : ControlMessage()
    /**
     * FR-11: the Phone revokes its own Paired Device on the PC. Authenticated
     * by the TLS peer certificate, so a Phone can only revoke itself; the PC
     * deletes the entry and ends its Session immediately.
     */
    data class Revoke(val v: Int) : ControlMessage()
    data class RevokeResult(val v: Int, val reason: String? = null) : ControlMessage()
    /** Issue #23 (Q13): the Phone cancels its Pairing Attempt (same rule as `revoke`). */
    data class Cancel(val v: Int) : ControlMessage()
    data class Offer(val v: Int, val nonce: String) : ControlMessage()
    data class SubmitResult(
        val v: Int,
        val accepted: Boolean,
        val attemptsRemaining: Int,
        val reason: String? = null,
    ) : ControlMessage()
    data class Success(val v: Int, val deviceId: String) : ControlMessage()
    data class Error(val v: Int, val reason: String) : ControlMessage()

    fun toJson(): String = when (this) {
        is Hello -> obj("hello") { put("displayName", displayName); put("phoneCert", phoneCert) }
        is Submit -> obj("submit") { put("value", value) }
        is Confirm -> obj("confirm")
        is Input -> obj("input") { put("payload", payload) }
        is Resume -> obj("resume")
        is ResumeResult -> obj("resume_result") {
            put("accepted", accepted)
            reason?.let { put("reason", it) }
        }
        is Heartbeat -> obj("heartbeat")
        is HeartbeatResult -> obj("heartbeat_result")
        is Revoke -> obj("revoke")
        is Cancel -> obj("cancel")
        is RevokeResult -> obj("revoke_result") {
            reason?.let { put("reason", it) }
        }
        is Offer -> obj("offer") { put("nonce", nonce) }
        is SubmitResult -> obj("submit_result") {
            put("accepted", accepted)
            put("attemptsRemaining", attemptsRemaining)
            reason?.let { put("reason", it) }
        }
        is Success -> obj("success") { put("deviceId", deviceId) }
        is Error -> obj("error") { put("reason", reason) }
    }.toString()

    private fun obj(type: String, extra: JSONObject.() -> Unit = {}): JSONObject =
        JSONObject().put("type", type).put("v", PROTOCOL_VERSION).apply(extra)

    companion object {
        const val PROTOCOL_VERSION: Int = 1

        fun fromJson(line: String): ControlMessage? = runCatching {
            val json = JSONObject(line)
            val v = json.optInt("v", -1)
            when (json.getString("type")) {
                "hello" -> Hello(v, json.getString("displayName"), json.getString("phoneCert"))
                "submit" -> Submit(v, json.getString("value"))
                "confirm" -> Confirm(v)
                "input" -> Input(v, json.getString("payload"))
                "resume" -> Resume(v)
                "resume_result" -> ResumeResult(
                    v,
                    json.getBoolean("accepted"),
                    json.optString("reason").takeIf { it.isNotEmpty() },
                    json.optLong("epoch", 0L),
                )
                "heartbeat" -> Heartbeat(v)
                "heartbeat_result" -> HeartbeatResult(v)
                "revoke" -> Revoke(v)
                "cancel" -> Cancel(v)
                "revoke_result" -> RevokeResult(
                    v,
                    json.optString("reason").takeIf { it.isNotEmpty() },
                )
                "offer" -> Offer(v, json.getString("nonce"))
                "submit_result" -> SubmitResult(
                    v,
                    json.getBoolean("accepted"),
                    json.getInt("attemptsRemaining"),
                    json.optString("reason").takeIf { it.isNotEmpty() },
                )
                "success" -> Success(v, json.getString("deviceId"))
                "error" -> Error(v, json.getString("reason"))
                else -> null
            }
        }.getOrNull()
    }
}
