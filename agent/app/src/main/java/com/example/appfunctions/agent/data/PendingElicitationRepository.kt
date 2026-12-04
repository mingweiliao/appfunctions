/*
 * Copyright 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.example.appfunctions.agent.data

import androidx.appfunctions.AppFunctionInputResponse
import androidx.appfunctions.metadata.AppFunctionMetadata
import com.example.appfunctions.agent.data.db.entities.MessageEntity
import com.example.appfunctions.agent.domain.LlmResponsePart

/**
 * An app function call waiting for the user to finish a
 * [androidx.appfunctions.AppFunctionElicitationRequest.PendingAction] before it is retried.
 *
 * @property message The user message the agent was processing when the function asked for input.
 * @property interactionId The LLM interaction that contains [toolCall].
 * @property toolCall The model's call of [function], retried with the same arguments.
 * @property function The function that asked for input.
 * @property inputKey The key of the pending action request, used for the retry's input response.
 * @property previousInputResponses The input responses already sent with this call.
 * @property sealedRequestState The opaque state the function returned with its input request, sent
 *   back unchanged with the retry.
 */
data class PendingElicitation(
    val message: MessageEntity,
    val interactionId: String,
    val toolCall: LlmResponsePart.ToolCall,
    val function: AppFunctionMetadata,
    val inputKey: String,
    val previousInputResponses: Map<String, AppFunctionInputResponse>,
    val sealedRequestState: ByteArray?,
)

/** Repository to manage app function calls waiting for a pending action, keyed by pending intent ID. */
interface PendingElicitationRepository {
    /** Caches a [PendingElicitation] for the pending intent [pendingIntentId] transiently. */
    fun savePendingElicitation(
        pendingIntentId: String,
        pendingElicitation: PendingElicitation,
    )

    /** Returns whether the pending intent [pendingIntentId] belongs to a [PendingElicitation]. */
    fun hasPendingElicitation(pendingIntentId: String): Boolean

    /** Consumes the [PendingElicitation] of [pendingIntentId], making it no longer valid. */
    fun consumePendingElicitation(pendingIntentId: String): PendingElicitation?
}
