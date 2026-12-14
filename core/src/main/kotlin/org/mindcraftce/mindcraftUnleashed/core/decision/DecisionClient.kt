package org.mindcraftce.mindcraftUnleashed.core.decision

fun interface DecisionClient {
    suspend fun decide(request: DecisionRequest): DecisionResult
}
