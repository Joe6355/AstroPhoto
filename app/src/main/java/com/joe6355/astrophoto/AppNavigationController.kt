package com.joe6355.astrophoto

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

internal enum class AppScreen {
    Diagnostics, DiagnosticsDetails, Camera, Sessions, SessionDetails,
    Settings, Help, About, SelfCheck, Privacy, NightPlanner
}

/** Navigation state has one owner; screen composables only dispatch actions. */
internal class AppNavigationController {
    val currentScreen = mutableStateOf(AppScreen.Diagnostics)
    val showExitDialog = mutableStateOf(false)
    private val backStack = mutableListOf<AppScreen>()
    var cameraGuide by mutableStateOf<SkyGuide?>(null)
        private set
    var showCameraGuide by mutableStateOf(false)
        private set

    fun openGuidedCamera(guide: SkyGuide) {
        cameraGuide = guide
        showCameraGuide = true
        navigateTo(AppScreen.Camera)
    }

    fun hideCameraGuide() {
        showCameraGuide = false
    }

    private fun clearCameraGuide() {
        cameraGuide = null
        showCameraGuide = false
    }

    fun navigateTo(screen: AppScreen) {
        if (currentScreen.value != screen) {
            backStack += currentScreen.value
            currentScreen.value = screen
        }
    }

    fun navigateBack() {
        if (currentScreen.value == AppScreen.Camera) clearCameraGuide()
        when {
            backStack.isNotEmpty() -> currentScreen.value = backStack.removeAt(backStack.lastIndex)
            currentScreen.value != AppScreen.Diagnostics -> currentScreen.value = AppScreen.Diagnostics
            else -> showExitDialog.value = true
        }
    }

    fun navigateToSessionsAfterDelete() {
        clearCameraGuide()
        backStack.clear()
        backStack += AppScreen.Diagnostics
        currentScreen.value = AppScreen.Sessions
    }

    /** Root tabs must not accumulate a history of repeated tab selections. */
    fun navigateTopLevel(screen: AppScreen) {
        require(screen == AppScreen.Diagnostics || screen == AppScreen.Camera || screen == AppScreen.Sessions)
        if (currentScreen.value == screen) return
        clearCameraGuide()
        backStack.clear()
        if (screen != AppScreen.Diagnostics) backStack += AppScreen.Diagnostics
        showExitDialog.value = false
        currentScreen.value = screen
    }
}
