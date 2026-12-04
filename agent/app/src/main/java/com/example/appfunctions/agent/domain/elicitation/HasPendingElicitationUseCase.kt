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
package com.example.appfunctions.agent.domain.elicitation

import com.example.appfunctions.agent.data.PendingElicitationRepository
import javax.inject.Inject

/**
 * Use case to check whether the pending intent [pendingIntentId] belongs to an app function call
 * waiting for it, in which case it must be launched for a result so the call can be retried.
 */
class HasPendingElicitationUseCase
    @Inject
    constructor(private val pendingElicitationRepository: PendingElicitationRepository) {
        operator fun invoke(pendingIntentId: String): Boolean = pendingElicitationRepository.hasPendingElicitation(pendingIntentId)
    }
