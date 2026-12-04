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
package com.example.chatapp.appfunctions

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.example.chatapp.data.DeleteConfirmationRepository
import com.example.chatapp.shared.R
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Asks the user to confirm deleting a message requested through the "deleteMessage" AppFunction.
 *
 * Launched by the caller from the [androidx.appfunctions.AppFunctionElicitationRequest.PendingAction]
 * that "deleteMessage" returns. If the user confirms, the approval is recorded in
 * [DeleteConfirmationRepository] and the result is [RESULT_OK]; otherwise the result is
 * [RESULT_CANCELED]. The caller then calls "deleteMessage" again, which deletes the message only if
 * it finds the approval.
 */
@AndroidEntryPoint
class ConfirmDeleteMessageActivity : ComponentActivity() {
    @Inject lateinit var deleteConfirmationRepository: DeleteConfirmationRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val confirmationId = intent.getStringExtra(EXTRA_CONFIRMATION_ID)
        if (confirmationId == null) {
            finishWithResult(RESULT_CANCELED)
            return
        }
        val messagePreview = intent.getStringExtra(EXTRA_MESSAGE_PREVIEW).orEmpty()

        setContent {
            ConfirmDeleteTheme {
                AlertDialog(
                    onDismissRequest = { finishWithResult(RESULT_CANCELED) },
                    title = { Text(stringResource(R.string.confirm_delete_message_title)) },
                    text = { Text(messagePreview) },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                deleteConfirmationRepository.approve(confirmationId)
                                finishWithResult(RESULT_OK)
                            },
                        ) {
                            Text(stringResource(R.string.confirm_delete_message_delete))
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { finishWithResult(RESULT_CANCELED) }) {
                            Text(stringResource(android.R.string.cancel))
                        }
                    },
                )
            }
        }
    }

    private fun finishWithResult(resultCode: Int) {
        setResult(resultCode)
        finish()
    }

    companion object {
        private const val EXTRA_CONFIRMATION_ID = "com.example.chatapp.extra.CONFIRMATION_ID"
        private const val EXTRA_MESSAGE_PREVIEW = "com.example.chatapp.extra.MESSAGE_PREVIEW"

        /**
         * Creates the intent asking to approve the confirmation request [confirmationId] of
         * [DeleteConfirmationRepository], showing [messagePreview].
         */
        fun createIntent(
            context: Context,
            confirmationId: String,
            messagePreview: String,
        ): Intent =
            Intent(context, ConfirmDeleteMessageActivity::class.java)
                // A distinct data URI per request, so their PendingIntents don't replace each other.
                .setData(Uri.fromParts("chatapp-confirm-delete", confirmationId, null))
                .putExtra(EXTRA_CONFIRMATION_ID, confirmationId)
                .putExtra(EXTRA_MESSAGE_PREVIEW, messagePreview)
    }
}

/** Material 3 theme for the dialog, using dynamic color where available. */
@Composable
private fun ConfirmDeleteTheme(content: @Composable () -> Unit) {
    val darkTheme = isSystemInDarkTheme()
    val colorScheme =
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                val context = LocalContext.current
                if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            }
            darkTheme -> darkColorScheme()
            else -> lightColorScheme()
        }
    MaterialTheme(colorScheme = colorScheme, content = content)
}
