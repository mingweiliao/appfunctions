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
package com.example.appfunctions.agent.domain

import android.app.PendingIntent
import android.util.Log
import androidx.appfunctions.AppFunctionElicitationRequest
import androidx.appfunctions.AppFunctionElicitationResponse
import androidx.appfunctions.AppFunctionInputResponse
import androidx.appfunctions.metadata.AppFunctionMetadata
import com.example.appfunctions.agent.data.AgentInternalTools
import com.example.appfunctions.agent.data.LlmProviderName
import com.example.appfunctions.agent.data.PendingElicitation
import com.example.appfunctions.agent.data.SettingsRepository
import com.example.appfunctions.agent.data.ToolDiscoveryTools
import com.example.appfunctions.agent.data.db.entities.MessageAttachment
import com.example.appfunctions.agent.data.db.entities.MessageEntity
import com.example.appfunctions.agent.data.db.entities.MessageProcessingStatus
import com.example.appfunctions.agent.data.db.entities.MessageRole
import com.example.appfunctions.agent.data.db.entities.ThreadEntity
import com.example.appfunctions.agent.domain.appfunction.AppFunctionExceptionFormatter
import com.example.appfunctions.agent.domain.appfunction.ConvertInputToAppFunctionDataUseCase
import com.example.appfunctions.agent.domain.appfunction.ExecuteAppFunctionResult
import com.example.appfunctions.agent.domain.appfunction.ExecuteAppFunctionUseCase
import com.example.appfunctions.agent.domain.appfunction.GetAppFunctionsParams
import com.example.appfunctions.agent.domain.appfunction.GetAppFunctionsUseCase
import com.example.appfunctions.agent.domain.appfunction.LoadResultImagesUseCase
import com.example.appfunctions.agent.domain.appfunction.ResolveRemoteFileToLocalUriUseCase
import com.example.appfunctions.agent.domain.appfunction.SkippedResultImage
import com.example.appfunctions.agent.domain.chat.ManageThreadsUseCase
import com.example.appfunctions.agent.domain.chat.ObservePendingMessagesUseCase
import com.example.appfunctions.agent.domain.chat.SendMessageUseCase
import com.example.appfunctions.agent.domain.chat.UpdateMessageParams
import com.example.appfunctions.agent.domain.chat.UpdateMessageUseCase
import com.example.appfunctions.agent.domain.chat.UpdateThreadParams
import com.example.appfunctions.agent.domain.chat.UpdateThreadUseCase
import com.example.appfunctions.agent.domain.elicitation.ConsumePendingElicitationUseCase
import com.example.appfunctions.agent.domain.elicitation.SavePendingElicitationUseCase
import com.example.appfunctions.agent.domain.pendingintent.SavePendingIntentUseCase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Orchestrates the interaction between the LLM, AppFunctions, and the chat repository. */
@Singleton
class AgentOrchestrator
    @Inject
    constructor(
        private val manageThreadsUseCase: ManageThreadsUseCase,
        private val observePendingMessagesUseCase: ObservePendingMessagesUseCase,
        private val sendMessageUseCase: SendMessageUseCase,
        private val updateMessageUseCase: UpdateMessageUseCase,
        private val updateThreadUseCase: UpdateThreadUseCase,
        private val llmProviderFactory: LlmProviderFactory,
        private val settingsRepository: SettingsRepository,
        private val getAppFunctionsUseCase: GetAppFunctionsUseCase,
        private val resolveRemoteFileToLocalUriUseCase: ResolveRemoteFileToLocalUriUseCase,
        private val convertInputToAppFunctionDataUseCase: ConvertInputToAppFunctionDataUseCase,
        private val executeAppFunctionUseCase: ExecuteAppFunctionUseCase,
        private val loadResultImagesUseCase: LoadResultImagesUseCase,
        private val savePendingIntentUseCase: SavePendingIntentUseCase,
        private val savePendingElicitationUseCase: SavePendingElicitationUseCase,
        private val consumePendingElicitationUseCase: ConsumePendingElicitationUseCase,
    ) {
        private val _status = MutableStateFlow<AgentStatus>(AgentStatus.Idle)

        /** The current status of the agent. */
        val status: StateFlow<AgentStatus> = _status.asStateFlow()

        /**
         * Observes messages for a specific thread and processes any pending agent responses. This
         * method suspends and collects messages until cancelled.
         */
        suspend fun observeAndProcessMessages(threadId: String) =
            coroutineScope {
                val threadStateFlow =
                    manageThreadsUseCase.getThread(
                        threadId,
                    ).stateIn(this, SharingStarted.Eagerly, null)

                observePendingMessagesUseCase(threadId).collect { message ->
                    if (message != null) {
                        val thread = threadStateFlow.filterNotNull().first()
                        processMessage(message, thread)
                    }
                }
            }

        /**
         * Retries the app function call that waited for the user to finish the pending action of
         * [pendingIntentId], then continues the agent turn with its result.
         *
         * Called after the pending action's activity finishes. The retry answers the pending action
         * request with [AppFunctionElicitationResponse.ActionFinished]; the app determines the
         * outcome of the user's interaction from its own state.
         */
        suspend fun resumePendingElicitation(pendingIntentId: String) {
            val pendingElicitation = consumePendingElicitationUseCase(pendingIntentId) ?: return
            val thread =
                manageThreadsUseCase.getThread(pendingElicitation.message.threadId).filterNotNull().first()
            processMessage(pendingElicitation.message, thread, resumeFrom = pendingElicitation)
        }

        /**
         * Runs the agent turn for [message]. If [resumeFrom] is set, the turn continues from the call
         * that waited for a pending action instead of starting with [message]'s text.
         */
        private suspend fun processMessage(
            message: MessageEntity,
            thread: ThreadEntity,
            resumeFrom: PendingElicitation? = null,
        ) {
            _status.value = AgentStatus.Thinking

            try {
                val provider = thread.llmModel.providerName
                val apiKey = getApiKey(provider)
                if (apiKey == null) {
                    completeMessageWithError(
                        message.messageId,
                        message.threadId,
                        "API key is missing for ${provider.name}",
                    )
                    _status.value = AgentStatus.Idle
                    return
                }

                val targetPackage = message.targetPackageName
                val targetPackageNames =
                    if (targetPackage != null) {
                        setOf(targetPackage)
                    } else {
                        null
                    }

                // Messages targeting a single app skip progressive disclosure to avoid extra
                // round trips; the target app's functions are sent in full.
                val progressiveToolDisclosure =
                    targetPackage == null && settingsRepository.progressiveToolDisclosure.first()

                val tools =
                    getAppFunctionsUseCase(
                        GetAppFunctionsParams(
                            targetPackageNames = targetPackageNames,
                            isEnabled = true,
                            isConnected = true,
                            includeInternalTools = true,
                            progressiveToolDisclosure = progressiveToolDisclosure,
                        ),
                    ).first().values.flatten()

                runInteractionLoop(
                    message = message,
                    thread = thread,
                    apiKey = apiKey,
                    // The waiting function may have been loaded through tool discovery.
                    tools =
                        if (resumeFrom == null || tools.any { it.name == resumeFrom.function.name }) {
                            tools
                        } else {
                            tools + resumeFrom.function
                        },
                    progressiveToolDisclosure = progressiveToolDisclosure,
                    initialInput = message.textContent,
                    resumeFrom = resumeFrom,
                )

                _status.value = AgentStatus.Idle
            } catch (e: CancellationException) {
                _status.value = AgentStatus.Idle
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Error processing message", e)
                completeMessageWithError(
                    message.messageId,
                    message.threadId,
                    e.message ?: "Unknown error occurred",
                )
                _status.value = AgentStatus.Idle
            }
        }

        private suspend fun runInteractionLoop(
            message: MessageEntity,
            thread: ThreadEntity,
            apiKey: String,
            tools: List<AppFunctionMetadata>,
            progressiveToolDisclosure: Boolean,
            initialInput: String,
            resumeFrom: PendingElicitation? = null,
        ) {
            val provider = thread.llmModel.providerName
            val modelName = thread.llmModel.modelName
            val llmProvider = llmProviderFactory.getProvider(provider)
            val serviceTier = settingsRepository.serviceTier.first()

            var previousInteractionId = thread.latestInteractionId
            var currentToolOutputs = emptyList<ToolOutput>()
            var continueLoop = true
            val currentInput = initialInput
            val capturedAttachments = mutableListOf<MessageAttachment>()
            // Tools declared to the model. Functions loaded through tool discovery are appended for
            // the rest of this agent turn only; nothing is kept across messages.
            val activeTools = tools.toMutableList()

            if (progressiveToolDisclosure && activeTools.any { it.isToolDiscoveryTool() }) {
                _status.value = AgentStatus.CheckingCapabilities
            }

            if (resumeFrom != null) {
                // Retry the waiting call now that the pending action finished, and answer the
                // model's call from the interaction that made it.
                val toolResult =
                    executeToolCalls(
                        listOf(resumeFrom.toolCall),
                        activeTools,
                        progressiveToolDisclosure,
                        message,
                        capturedAttachments,
                        inputResponses =
                            resumeFrom.previousInputResponses +
                                (resumeFrom.inputKey to AppFunctionElicitationResponse.ActionFinished()),
                        sealedRequestState = resumeFrom.sealedRequestState,
                    )
                when (
                    val handleResult =
                        handleToolCallsResult(toolResult, textContent = "", message, resumeFrom.interactionId)
                ) {
                    is HandleResult.Continue -> {
                        currentToolOutputs = handleResult.toolOutputs
                        previousInteractionId = handleResult.interactionId
                    }

                    is HandleResult.Stop -> {
                        continueLoop = false
                    }
                }
            }

            while (continueLoop) {
                val llmInput = prepareLlmInput(currentToolOutputs, currentInput)

                currentToolOutputs = emptyList()
                val response =
                    llmProvider.generateResponse(
                        previousInteractionId = previousInteractionId,
                        input = llmInput,
                        tools = activeTools.toList(),
                        apiKey = apiKey,
                        modelName = modelName,
                        serviceTier = serviceTier,
                    )

                when (
                    val handleResult =
                        handleLlmResponse(
                            response,
                            message,
                            activeTools,
                            progressiveToolDisclosure,
                            capturedAttachments,
                        )
                ) {
                    is HandleResult.Continue -> {
                        currentToolOutputs = handleResult.toolOutputs
                        previousInteractionId = handleResult.interactionId
                    }

                    is HandleResult.Stop -> {
                        continueLoop = false
                    }
                }
            }
        }

        private suspend fun getApiKey(provider: LlmProviderName): String? {
            return when (provider) {
                LlmProviderName.GEMINI -> settingsRepository.geminiApiKey.first()
            }
        }

        private fun prepareLlmInput(
            currentToolOutputs: List<ToolOutput>,
            currentInput: String,
        ): LlmInput {
            return if (currentToolOutputs.isNotEmpty()) {
                LlmInput.ToolResponse(currentToolOutputs)
            } else {
                LlmInput.UserMessage(currentInput)
            }
        }

        private sealed class HandleResult {
            data class Continue(val toolOutputs: List<ToolOutput>, val interactionId: String) :
                HandleResult()

            object Stop : HandleResult()
        }

        private sealed class ExecuteToolCallsResult {
            data class Success(val toolOutputs: List<ToolOutput>) : ExecuteToolCallsResult()

            data class PendingIntentAction(
                val pendingIntentId: String,
                val pendingIntent: PendingIntent,
            ) : ExecuteToolCallsResult()

            /**
             * [function] asked the user to finish a pending action in its app before [toolCall] can
             * be retried.
             */
            data class PendingAction(
                val pendingIntentId: String,
                val pendingIntent: PendingIntent,
                val displayMessage: String,
                val toolCall: LlmResponsePart.ToolCall,
                val function: AppFunctionMetadata,
                val inputKey: String,
                val inputResponses: Map<String, AppFunctionInputResponse>,
                val sealedRequestState: ByteArray?,
            ) : ExecuteToolCallsResult()

            object Error : ExecuteToolCallsResult()
        }

        private suspend fun handleLlmResponse(
            response: LlmResponse,
            message: MessageEntity,
            activeTools: MutableList<AppFunctionMetadata>,
            progressiveToolDisclosure: Boolean,
            capturedAttachments: MutableList<MessageAttachment>,
        ): HandleResult {
            return when (response) {
                is LlmResponse.Success -> {
                    updateThreadUseCase(
                        message.threadId,
                        UpdateThreadParams(interactionId = response.interactionId),
                    )
                    updateMessageUseCase(
                        message.messageId,
                        UpdateMessageParams(status = MessageProcessingStatus.PROCESSED),
                    )

                    val toolCalls =
                        response.parts.filter {
                            it is LlmResponsePart.ToolCall || it is LlmResponsePart.UnknownToolCall
                        }
                    val textParts = response.parts.filterIsInstance<LlmResponsePart.Text>()

                    val textContent = textParts.joinToString("\n") { it.text }

                    if (toolCalls.isNotEmpty()) {
                        val toolResult =
                            executeToolCalls(
                                toolCalls,
                                activeTools,
                                progressiveToolDisclosure,
                                message,
                                capturedAttachments,
                            )
                        handleToolCallsResult(toolResult, textContent, message, response.interactionId)
                    } else {
                        if (textContent.isNotEmpty() || capturedAttachments.isNotEmpty()) {
                            sendMessageUseCase(
                                threadId = message.threadId,
                                role = MessageRole.ASSISTANT,
                                textContent = textContent,
                                processingStatus = MessageProcessingStatus.PROCESSED,
                                attachments = capturedAttachments,
                            )
                        }
                        HandleResult.Stop
                    }
                }

                is LlmResponse.Error -> {
                    Log.e(TAG, "LLM Error: ${response.errorMessage}")
                    completeMessageWithError(
                        message.messageId,
                        message.threadId,
                        response.errorMessage,
                    )
                    _status.value = AgentStatus.Idle
                    HandleResult.Stop
                }
            }
        }

        /**
         * Handles the result of the tool calls the model made in [interactionId], along with the
         * model's [textContent] from the same response.
         */
        private suspend fun handleToolCallsResult(
            toolResult: ExecuteToolCallsResult,
            textContent: String,
            message: MessageEntity,
            interactionId: String,
        ): HandleResult =
            when (toolResult) {
                is ExecuteToolCallsResult.Success -> {
                    if (textContent.isNotEmpty()) {
                        sendMessageUseCase(
                            threadId = message.threadId,
                            role = MessageRole.ASSISTANT,
                            textContent = textContent,
                            processingStatus = MessageProcessingStatus.PROCESSED,
                        )
                    }
                    HandleResult.Continue(toolResult.toolOutputs, interactionId)
                }

                is ExecuteToolCallsResult.PendingIntentAction -> {
                    savePendingIntentUseCase(
                        toolResult.pendingIntentId,
                        toolResult.pendingIntent,
                    )
                    sendMessageUseCase(
                        threadId = message.threadId,
                        role = MessageRole.ASSISTANT,
                        textContent = textContent,
                        processingStatus = MessageProcessingStatus.PROCESSED,
                        pendingIntentId = toolResult.pendingIntentId,
                    )
                    HandleResult.Stop
                }

                is ExecuteToolCallsResult.PendingAction -> {
                    // Park the call until the user finishes the pending action, which resumes the
                    // turn through resumePendingElicitation.
                    savePendingIntentUseCase(
                        toolResult.pendingIntentId,
                        toolResult.pendingIntent,
                    )
                    savePendingElicitationUseCase(
                        toolResult.pendingIntentId,
                        PendingElicitation(
                            message = message,
                            interactionId = interactionId,
                            toolCall = toolResult.toolCall,
                            function = toolResult.function,
                            inputKey = toolResult.inputKey,
                            previousInputResponses = toolResult.inputResponses,
                            sealedRequestState = toolResult.sealedRequestState,
                        ),
                    )
                    sendMessageUseCase(
                        threadId = message.threadId,
                        role = MessageRole.ASSISTANT,
                        textContent =
                            listOf(textContent, toolResult.displayMessage)
                                .filter { it.isNotBlank() }
                                .joinToString("\n\n"),
                        processingStatus = MessageProcessingStatus.PROCESSED,
                        pendingIntentId = toolResult.pendingIntentId,
                    )
                    HandleResult.Stop
                }

                is ExecuteToolCallsResult.Error -> {
                    HandleResult.Stop
                }
            }

        /**
         * Executes the model's [toolCalls].
         *
         * @param inputResponses Answers to the input requests of a previous call, sent with every
         *   call in [toolCalls]. Only set when retrying a single call that waited for input.
         * @param sealedRequestState The opaque state of the previous call, sent back unchanged with
         *   every call in [toolCalls]. Only set when retrying a single call that waited for input.
         */
        private suspend fun executeToolCalls(
            toolCalls: List<LlmResponsePart>,
            activeTools: MutableList<AppFunctionMetadata>,
            progressiveToolDisclosure: Boolean,
            message: MessageEntity,
            capturedAttachments: MutableList<MessageAttachment>,
            inputResponses: Map<String, AppFunctionInputResponse> = emptyMap(),
            sealedRequestState: ByteArray? = null,
        ): ExecuteToolCallsResult {
            val results = mutableListOf<ToolOutput>()
            val attachments = mutableListOf<MessageAttachment>()
            val exploredApps = mutableListOf<String>()
            val discoveredTools = mutableListOf<AppFunctionMetadata>()
            var invokedAppFunction = false
            for (part in toolCalls) {
                val toolCall =
                    when (part) {
                        is LlmResponsePart.ToolCall -> part
                        is LlmResponsePart.UnknownToolCall -> {
                            results.add(
                                ToolOutput(
                                    functionId = part.name,
                                    callId = part.callId,
                                    result = unavailableFunctionResult(part.name, progressiveToolDisclosure),
                                ),
                            )
                            continue
                        }
                        else -> continue
                    }

                val matchingTool =
                    activeTools.find {
                        it.packageName == toolCall.packageName && it.id == toolCall.functionId
                    }
                if (matchingTool == null) {
                    results.add(
                        ToolOutput(
                            functionId = toolCall.functionId,
                            callId = toolCall.callId,
                            result =
                                unavailableFunctionResult(
                                    toolCall.functionId,
                                    progressiveToolDisclosure,
                                ),
                        ),
                    )
                    continue
                }

                if (matchingTool.isToolDiscoveryTool()) {
                    if (matchingTool.id == AgentInternalTools.EXPAND_TOOL_DESCRIPTION) {
                        (toolCall.arguments[ToolDiscoveryTools.PARAM_PACKAGE_NAME] as? String)
                            ?.let(exploredApps::add)
                    }
                } else {
                    invokedAppFunction = true
                    _status.value = AgentStatus.InvokingTool(toolCall.functionId, toolCall.packageName)
                }

                val inputs = toolCall.arguments.filterNotNullValues()
                val convertedLocalFileInput =
                    resolveRemoteFileToLocalUriUseCase(
                        parameters = matchingTool.parameters,
                        components = matchingTool.packageMetadata.components,
                        inputs = inputs,
                    )
                val appFunctionDataResult =
                    convertInputToAppFunctionDataUseCase(
                        parameters = matchingTool.parameters,
                        components = matchingTool.packageMetadata.components,
                        inputs = convertedLocalFileInput,
                    )
                if (appFunctionDataResult.isFailure) {
                    val exception = appFunctionDataResult.exceptionOrNull()
                    if (exception is CancellationException) {
                        throw exception
                    }
                    val errorMessage =
                        "Failed to convert arguments for ${toolCall.functionId}\n $exception"
                    if (exception != null) {
                        Log.e(TAG, errorMessage, exception)
                    }
                    completeMessageWithError(
                        message.messageId,
                        message.threadId,
                        errorMessage,
                    )
                    return ExecuteToolCallsResult.Error
                }

                when (
                    val executionResult =
                        executeAppFunctionUseCase(
                            function = matchingTool,
                            parameters = appFunctionDataResult.getOrThrow(),
                            threadId = message.threadId,
                            inputResponses = inputResponses,
                            sealedRequestState = sealedRequestState,
                        )
                ) {
                    is ExecuteAppFunctionResult.Data -> {
                        val resultImages = loadResultImagesUseCase(matchingTool, executionResult)
                        results.add(
                            ToolOutput(
                                functionId = toolCall.functionId,
                                callId = toolCall.callId,
                                result = executionResult.formattedJson + resultImages.skipped.toNotes(),
                                images = resultImages.images,
                            ),
                        )
                        executionResult.toAttachment()?.let(attachments::add)
                    }

                    is ExecuteAppFunctionResult.ToolsDiscovered -> {
                        results.add(
                            ToolOutput(
                                functionId = toolCall.functionId,
                                callId = toolCall.callId,
                                result = executionResult.formattedJson,
                            ),
                        )
                        discoveredTools.addAll(executionResult.tools)
                        val newTools =
                            executionResult.tools.filter { tool ->
                                activeTools.none { it.name == tool.name }
                            }
                        activeTools.addAll(newTools)
                    }

                    is ExecuteAppFunctionResult.PendingIntentAction -> {
                        return ExecuteToolCallsResult.PendingIntentAction(
                            pendingIntentId = UUID.randomUUID().toString(),
                            pendingIntent = executionResult.pendingIntent,
                        )
                    }

                    is ExecuteAppFunctionResult.InputRequired -> {
                        val pendingAction =
                            executionResult.exception.inputRequests.entries.firstNotNullOfOrNull { (key, request) ->
                                (request as? AppFunctionElicitationRequest.PendingAction)?.let { key to it }
                            }
                        if (pendingAction != null) {
                            val (inputKey, request) = pendingAction
                            return ExecuteToolCallsResult.PendingAction(
                                pendingIntentId = UUID.randomUUID().toString(),
                                pendingIntent = request.pendingIntent,
                                displayMessage = request.displayMessage.toString(),
                                toolCall = toolCall,
                                function = matchingTool,
                                inputKey = inputKey,
                                inputResponses = inputResponses,
                                sealedRequestState = executionResult.exception.sealedRequestState,
                            )
                        }
                        // Other input requests, such as forms, aren't supported yet.
                        results.add(
                            ToolOutput(
                                functionId = toolCall.functionId,
                                callId = toolCall.callId,
                                result =
                                    AppFunctionExceptionFormatter.format(
                                        executionResult.exception,
                                        toolCall.functionId,
                                    ),
                            ),
                        )
                    }

                    is ExecuteAppFunctionResult.Error -> {
                        val exception = executionResult.exception
                        if (exception is CancellationException) {
                            throw exception
                        }
                        val appFunctionException =
                            AppFunctionExceptionFormatter.getAppFunctionException(exception)
                        if (appFunctionException != null) {
                            results.add(
                                ToolOutput(
                                    functionId = toolCall.functionId,
                                    callId = toolCall.callId,
                                    result =
                                        AppFunctionExceptionFormatter.format(
                                            appFunctionException,
                                            toolCall.functionId,
                                        ),
                                ),
                            )
                        } else {
                            val errorMessage =
                                "Tool execution failed for ${toolCall.functionId}: ${exception.message}"
                            Log.e(TAG, errorMessage, exception)
                            completeMessageWithError(
                                message.messageId,
                                message.threadId,
                                errorMessage,
                            )
                            return ExecuteToolCallsResult.Error
                        }
                    }
                }
            }
            if (!invokedAppFunction) {
                toolDiscoveryStatus(exploredApps, discoveredTools)?.let { _status.value = it }
            }
            // The reply shows only the images of the latest turn that produced any, not the
            // intermediate ones of an iterative flow (e.g. generate → inspect → generate again).
            if (attachments.isNotEmpty()) {
                capturedAttachments.clear()
                capturedAttachments += attachments
            }
            return ExecuteToolCallsResult.Success(results)
        }

        /**
         * Summarizes the tool discovery calls of one model turn into a status. Loading functions
         * (L2) takes precedence over exploring apps (L1) when both happen in the same turn.
         */
        private fun toolDiscoveryStatus(
            exploredApps: List<String>,
            discoveredTools: List<AppFunctionMetadata>,
        ): AgentStatus? {
            if (discoveredTools.isNotEmpty()) {
                return AgentStatus.PlanningWithFunctions(
                    packageNames = discoveredTools.map { it.packageName }.distinct(),
                    functionNames = discoveredTools.map { it.id.toShortFunctionName() }.distinct(),
                )
            }
            return exploredApps.distinct().takeIf { it.isNotEmpty() }?.let {
                AgentStatus.ExploringApps(it)
            }
        }

        /** A recoverable result for a call to a function that is not declared in this turn. */
        private fun unavailableFunctionResult(
            name: String,
            progressiveToolDisclosure: Boolean,
        ): String {
            val hint =
                if (progressiveToolDisclosure) {
                    " Call ${AgentInternalTools.EXPAND_TOOL_DESCRIPTION} and then " +
                        "${AgentInternalTools.EXPAND_FUNCTION_DECLARATIONS}(package_name, " +
                        "function_ids) to load it before calling it."
                } else {
                    " Only call the functions declared in this request."
                }
            return buildJsonObject {
                put("error", "Function '$name' is not loaded.$hint")
            }.toString()
        }

        private fun AppFunctionMetadata.isToolDiscoveryTool(): Boolean = AgentInternalTools.isToolDiscoveryTool(this)

        private suspend fun completeMessageWithError(
            messageId: String,
            threadId: String,
            reason: String,
        ) {
            updateMessageUseCase(
                messageId,
                UpdateMessageParams(status = MessageProcessingStatus.PROCESSED),
            )
            sendMessageUseCase(
                threadId = threadId,
                role = MessageRole.ASSISTANT,
                textContent = reason,
                processingStatus = MessageProcessingStatus.FAILED,
            )
        }

        /** Tells the model which returned images it doesn't get, so it doesn't assume it sees them. */
        private fun List<SkippedResultImage>.toNotes(): String =
            joinToString(separator = "") { skipped ->
                "\nImage ${skipped.uri ?: "in the result"} was not attached because ${skipped.reason}."
            }

        private companion object {
            const val TAG = "AgentOrchestrator"
        }
    }
