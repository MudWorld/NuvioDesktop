package com.nuvio.app.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine

/**
 * iOS keeps one Compose host per tab and one per opened page, and the hidden ones go on running (on
 * the iPad all visited tabs even stay in the window). The native side tells here which tab is in front.
 */
internal object AppFrontTab {
    private val _name = MutableStateFlow("Home")
    val name: StateFlow<String> = _name.asStateFlow()

    fun select(tabName: String) {
        _name.value = tabName
    }
}

/** Called from Swift whenever another tab comes to the front. */
fun nativeFrontTabChanged(tabName: String) {
    AppFrontTab.select(tabName)
}

/** True while the user really looks at this host. Always true where the app has only one host. */
internal val LocalAppHostFront = staticCompositionLocalOf<StateFlow<Boolean>> { MutableStateFlow(true) }

/** True when this host's lifecycle is started and its tab (or any detail page) is selected. */
internal fun isAppHostFront(
    lifecycleState: Lifecycle.State,
    tabName: String?,
    selectedTabName: String,
): Boolean =
    lifecycleState.isAtLeast(Lifecycle.State.STARTED) &&
        (tabName == null || tabName.equals(selectedTabName, ignoreCase = true))

/** [tabName] is null for an opened page, which is only shown while its tab is in front. */
@Composable
internal fun rememberAppHostFront(manyHosts: Boolean, tabName: String?): StateFlow<Boolean> {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val front = remember { MutableStateFlow(!manyHosts) }
    LaunchedEffect(manyHosts, tabName, lifecycle) {
        if (!manyHosts) {
            front.value = true
            return@LaunchedEffect
        }
        try {
            combine(lifecycle.currentStateFlow, AppFrontTab.name) { state, selected ->
                isAppHostFront(state, tabName, selected)
            }.collect { front.value = it }
        } finally {
            front.value = false
        }
    }
    return front
}
