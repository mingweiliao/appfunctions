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

import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** Singleton implementation mapping dynamic pendingIntentId to [PendingElicitation]. */
@Singleton
class InMemoryPendingElicitationRepository
    @Inject
    constructor() : PendingElicitationRepository {
        private val elicitations = ConcurrentHashMap<String, PendingElicitation>()

        override fun savePendingElicitation(
            pendingIntentId: String,
            pendingElicitation: PendingElicitation,
        ) {
            elicitations[pendingIntentId] = pendingElicitation
        }

        override fun hasPendingElicitation(pendingIntentId: String): Boolean = elicitations.containsKey(pendingIntentId)

        override fun consumePendingElicitation(pendingIntentId: String): PendingElicitation? = elicitations.remove(pendingIntentId)
    }
