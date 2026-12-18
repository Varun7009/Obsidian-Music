package com.varun.obsidian.ui.main

import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject

@HiltViewModel
class AppViewModel @Inject constructor() : ViewModel() {
    private val _isPlayerMaximized = MutableStateFlow(false)
    val isPlayerMaximized: StateFlow<Boolean> = _isPlayerMaximized.asStateFlow()

    private val _currentRoute = MutableStateFlow("home")
    val currentRoute: StateFlow<String> = _currentRoute.asStateFlow()

    private val _isSelectionModeActive = MutableStateFlow(false)
    val isSelectionModeActive: StateFlow<Boolean> = _isSelectionModeActive.asStateFlow()

    fun setPlayerMaximized(maximized: Boolean) {
        _isPlayerMaximized.value = maximized
    }

    fun setRoute(route: String) {
        _currentRoute.value = route
    }

    fun setSelectionModeActive(active: Boolean) {
        _isSelectionModeActive.value = active
    }

    private val _searchTabResetTrigger = MutableStateFlow(0L)
    val searchTabResetTrigger: StateFlow<Long> = _searchTabResetTrigger.asStateFlow()

    fun triggerSearchTabReset() {
        _searchTabResetTrigger.value = System.currentTimeMillis()
    }
}
