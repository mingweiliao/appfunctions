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
package com.example.appfunctions.agent.ui.screens.agentdemo

import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.activity.result.ActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts

/**
 * Launches an app function's pending action [PendingIntent] for a result, so the agent can retry the
 * function once the launched activity finishes.
 *
 * Like [com.example.appfunctions.agent.domain.pendingintent.LaunchPendingIntentUseCase], it allows the
 * activity start with this app's privileges, since the target app that created the PendingIntent is
 * usually in the background.
 */
class StartPendingActionForResult : ActivityResultContract<PendingIntent, ActivityResult>() {
    private val startIntentSenderForResult = ActivityResultContracts.StartIntentSenderForResult()

    override fun createIntent(
        context: Context,
        input: PendingIntent,
    ): Intent {
        val options =
            ActivityOptions.makeBasic().apply {
                setPendingIntentBackgroundActivityStartMode(
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED,
                )
            }
        return startIntentSenderForResult
            .createIntent(context, IntentSenderRequest.Builder(input).build())
            .putExtra(
                ActivityResultContracts.StartActivityForResult.EXTRA_ACTIVITY_OPTIONS_BUNDLE,
                options.toBundle(),
            )
    }

    override fun parseResult(
        resultCode: Int,
        intent: Intent?,
    ): ActivityResult = startIntentSenderForResult.parseResult(resultCode, intent)
}
