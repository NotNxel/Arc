package com.arc.app.overlay

import android.view.View
import androidx.annotation.MainThread
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

/**
 * A ComposeView needs a LifecycleOwner and a SavedStateRegistryOwner in its view tree, which an
 * Activity provides for free but a Service does not. This owner stands in for the Activity:
 * one instance is shared by every overlay window the service adds.
 *
 * Lifecycle: [start] after creation (CREATED → RESUMED, so the window recomposer runs its frame
 * clock), [destroy] when the service goes away (cancels every recomposer).
 */
class ServiceComposeOwner : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {

    private val registry = LifecycleRegistry(this)
    private val savedState = SavedStateRegistryController.create(this)
    private val store = ViewModelStore()

    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = savedState.savedStateRegistry
    override val viewModelStore: ViewModelStore get() = store

    @MainThread
    fun start() {
        if (registry.currentState != Lifecycle.State.INITIALIZED) return
        savedState.performRestore(null) // also performs attach
        registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }

    @MainThread
    fun destroy() {
        val state = registry.currentState
        // LifecycleRegistry forbids INITIALIZED -> DESTROYED; nothing was composed then anyway.
        if (state != Lifecycle.State.DESTROYED && state != Lifecycle.State.INITIALIZED) {
            registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY) // dispatches PAUSE/STOP first
        }
        store.clear()
    }

    /** Must be called before the view is attached to the window manager. */
    fun attach(view: View) {
        view.setViewTreeLifecycleOwner(this)
        view.setViewTreeSavedStateRegistryOwner(this)
        view.setViewTreeViewModelStoreOwner(this)
    }
}
