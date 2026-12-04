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
package com.example.chatapp.data

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * Tracks requests to delete messages that wait for the user's confirmation in the app's own UI.
 *
 * Each request gets a confirmation ID, which the deleteMessage AppFunction sends to the caller in
 * its sealed request state and gets back on the retry. An approval covers only that request, can be
 * used once, and expires after [CONFIRMATION_TIMEOUT].
 */
@Singleton
class DeleteConfirmationRepository
    @Inject
    constructor() {
        private val confirmations = ConcurrentHashMap<String, Confirmation>()

        /**
         * Creates a confirmation request to delete [messageId] from the conversation with
         * [recipientId], and returns its ID.
         */
        fun createConfirmation(
            recipientId: String,
            messageId: String,
        ): String {
            val confirmationId = UUID.randomUUID().toString()
            confirmations[confirmationId] =
                Confirmation(recipientId, messageId, createdAt = System.currentTimeMillis())
            return confirmationId
        }

        /** Records that the user approved the confirmation request [confirmationId]. */
        fun approve(confirmationId: String) {
            confirmations.computeIfPresent(confirmationId) { _, confirmation ->
                confirmation.copy(isApproved = true)
            }
        }

        /**
         * Removes the confirmation request [confirmationId] and returns whether the user approved it,
         * before it expired, to delete [messageId] from the conversation with [recipientId].
         */
        fun consumeApproval(
            confirmationId: String,
            recipientId: String,
            messageId: String,
        ): Boolean {
            val confirmation = confirmations.remove(confirmationId) ?: return false
            return confirmation.isApproved &&
                confirmation.recipientId == recipientId &&
                confirmation.messageId == messageId &&
                System.currentTimeMillis() - confirmation.createdAt <= CONFIRMATION_TIMEOUT.inWholeMilliseconds
        }

        private data class Confirmation(
            val recipientId: String,
            val messageId: String,
            val createdAt: Long,
            val isApproved: Boolean = false,
        )

        companion object {
            /** How long a confirmation request stays valid. */
            val CONFIRMATION_TIMEOUT: Duration = 5.minutes
        }
    }
