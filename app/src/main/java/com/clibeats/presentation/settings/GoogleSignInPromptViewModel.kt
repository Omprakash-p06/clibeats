@file:Suppress("ForbiddenImport")

package com.clibeats.presentation.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.clibeats.data.auth.YouTubeAccountSession
import com.clibeats.data.auth.YouTubeAuthStore
import com.clibeats.data.home.HomeFeedRepository
import com.clibeats.data.preferences.AppPreferences
import com.clibeats.data.provider.YouTubeMusicProvider
import com.clibeats.presentation.component.Notices
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Coordinates the one-time v3.0.0 Google Sign-In prompt shown to users who haven't signed in yet.
 */
@HiltViewModel
class GoogleSignInPromptViewModel
    @Inject
    constructor(
        private val appPreferences: AppPreferences,
        private val youTubeAuthStore: YouTubeAuthStore,
        private val youTubeMusicProvider: YouTubeMusicProvider,
        private val homeFeedRepository: HomeFeedRepository,
        private val notices: Notices,
    ) : ViewModel() {
        val shouldPrompt: StateFlow<Boolean> =
            combine(
                youTubeAuthStore.session,
                appPreferences.googleSignInPromptShown,
            ) { session, alreadyShown ->
                session == null && !alreadyShown
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), false)

        fun dismissPrompt() {
            viewModelScope.launch { appPreferences.markGoogleSignInPromptShown() }
        }

        fun onSignedIn(session: YouTubeAccountSession) {
            viewModelScope.launch { appPreferences.markGoogleSignInPromptShown() }
            if (!youTubeAuthStore.save(session)) {
                notices.error("Sign-in session incomplete — please try again")
                return
            }
            youTubeMusicProvider.onAuthChanged()
            homeFeedRepository.clearDayCache()
            notices.show("Signed in with Google · YouTube Music")
            viewModelScope.launch {
                val profile = runCatching { youTubeMusicProvider.fetchAccountProfile() }.getOrNull()
                if (profile != null) {
                    youTubeAuthStore.updateProfile(profile.first, profile.second, profile.third)
                }
            }
        }
    }
