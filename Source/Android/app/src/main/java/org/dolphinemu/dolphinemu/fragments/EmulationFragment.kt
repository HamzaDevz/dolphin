// SPDX-License-Identifier: GPL-2.0-or-later

package org.dolphinemu.dolphinemu.fragments

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.os.Bundle
import android.os.Environment
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import org.dolphinemu.dolphinemu.NativeLibrary
import org.dolphinemu.dolphinemu.activities.EmulationActivity
import org.dolphinemu.dolphinemu.databinding.FragmentEmulationBinding
import org.dolphinemu.dolphinemu.features.dualscreen.GbaHostBridge
import org.dolphinemu.dolphinemu.features.dualscreen.GbaInputFocusManager
import org.dolphinemu.dolphinemu.features.input.model.InputOverrider
import org.dolphinemu.dolphinemu.features.netplay.NetplayManager
import org.dolphinemu.dolphinemu.features.settings.model.BooleanSetting
import org.dolphinemu.dolphinemu.features.settings.model.Settings
import org.dolphinemu.dolphinemu.overlay.InputOverlay
import org.dolphinemu.dolphinemu.utils.AfterDirectoryInitializationRunner
import org.dolphinemu.dolphinemu.utils.Log
import java.io.File

class EmulationFragment : Fragment(), SurfaceHolder.Callback {
    private var inputOverlay: InputOverlay? = null

    private var gamePaths: Array<String>? = null
    private var riivolution = false
    private var runWhenSurfaceIsValid = false
    private var loadPreviousTemporaryState = false
    private var launchSystemMenu = false

    private var emulationActivity: EmulationActivity? = null

    private var _binding: FragmentEmulationBinding? = null
    private val binding get() = _binding!!

    override fun onAttach(context: Context) {
        super.onAttach(context)
        if (context is EmulationActivity) {
            emulationActivity = context
            NativeLibrary.setEmulationActivity(context)
        } else {
            throw IllegalStateException("EmulationFragment must have EmulationActivity parent")
        }
    }

    /**
     * Initialize anything that doesn't depend on the layout / views in here.
     */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requireArguments().apply {
            gamePaths = getStringArray(KEY_GAMEPATHS)
            riivolution = getBoolean(KEY_RIIVOLUTION)
            launchSystemMenu = getBoolean(KEY_SYSTEM_MENU)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = FragmentEmulationBinding.inflate(inflater, container, false)
        return binding.root
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        // The new Surface created here will get passed to the native code via onSurfaceChanged.
        val surfaceView = binding.surfaceEmulation
        surfaceView.holder.addCallback(this)
        surfaceView.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                GbaInputFocusManager.clearFocus()
            }
            false
        }

        inputOverlay = binding.surfaceInputOverlay

        val doneButton = binding.doneControlConfig
        doneButton?.setOnClickListener { stopConfiguringControls() }

        if (inputOverlay != null) {
            view.post {
                val overlayX = inputOverlay!!.left
                val overlayY = inputOverlay!!.top
                inputOverlay?.setSurfacePosition(
                    Rect(
                        surfaceView.left - overlayX,
                        surfaceView.top - overlayY,
                        surfaceView.right - overlayX,
                        surfaceView.bottom - overlayY
                    )
                )
            }
        }

        view.post { applyGbaScreenMode() }
    }

    override fun onDestroyView() {
        GbaInputFocusManager.clearFocus()
        super.onDestroyView()
        _binding = null
    }

    override fun onResume() {
        super.onResume()
        if (NativeLibrary.IsGameMetadataValid()) {
            inputOverlay?.refreshControls()
        }

        AfterDirectoryInitializationRunner().runWithLifecycle(this) {
            run(emulationActivity!!.isActivityRecreated)
        }
    }

    override fun onPause() {
        if (NativeLibrary.IsRunningAndUnpaused() && !NativeLibrary.IsShowingAlertMessage()) {
            Log.debug("[EmulationFragment] Pausing emulation.")
            NativeLibrary.PauseEmulation(true)
        }
        super.onPause()
    }

    override fun onDestroy() {
        inputOverlay?.onDestroy()
        super.onDestroy()
    }

    override fun onDetach() {
        NativeLibrary.clearEmulationActivity()
        super.onDetach()
    }

    fun toggleInputOverlayVisibility(settings: Settings?) {
        BooleanSetting.MAIN_SHOW_INPUT_OVERLAY.setBoolean(
            settings!!, !BooleanSetting.MAIN_SHOW_INPUT_OVERLAY.boolean
        )

        inputOverlay?.refreshControls()
    }

    fun initInputPointer() = inputOverlay?.initTouchPointer()

    fun refreshInputOverlay() = inputOverlay?.refreshControls()

    fun refreshOverlayPointer() = inputOverlay?.refreshOverlayPointer()

    fun resetInputOverlay() = inputOverlay?.resetButtonPlacement()

    val isInternalGbaScreenVisible: Boolean
        get() = _binding != null &&
                (binding.surfaceGbaScreen.isVisible || binding.layoutGbaGrid.isVisible)

    fun toggleInternalGbaScreen(): Boolean {
        gbaScreenMode = when (gbaScreenMode) {
            GbaScreenMode.None -> GbaScreenMode.Grid
            GbaScreenMode.Grid -> GbaScreenMode.Single
            GbaScreenMode.Single -> GbaScreenMode.None
        }
        applyGbaScreenMode()
        return gbaScreenMode != GbaScreenMode.None
    }

    fun setInternalGbaScreenVisible(visible: Boolean) {
        gbaScreenMode = if (visible) GbaScreenMode.Single else GbaScreenMode.None
        applyGbaScreenMode()
    }

    private var gbaScreenMode = GbaScreenMode.Grid

    private fun applyGbaScreenMode() {
        val binding = _binding ?: return
        val gridActive = gbaScreenMode == GbaScreenMode.Grid

        binding.layoutGbaGrid.isVisible = gridActive
        binding.surfaceGbaScreen.isVisible = gbaScreenMode == GbaScreenMode.Single
        binding.surfaceGbaScreen.setInputFocusEnabled(gbaScreenMode == GbaScreenMode.Single)

        if (gridActive) {
            val gridViews = listOf(
                binding.gbaGridView0,
                binding.gbaGridView1,
                binding.gbaGridView2,
                binding.gbaGridView3
            )
            gridViews.forEachIndexed { index, view ->
                view.setDisplayedDevice(index)
                // Grid mode has no single-screen focus: the linked pads must stay live right
                // away. registerGba (inside setDisplayedDevice) mutes the GBA pad until its
                // screen is enabled; force-enable each device explicitly.
                InputOverrider.setGbaInputEnabled(index, true)
            }
        }
        val gridParams = binding.layoutGbaGrid.layoutParams
        gridParams.width =
            (resources.displayMetrics.widthPixels * (1f - GRID_WIDTH_FRACTION)).toInt()
        binding.layoutGbaGrid.layoutParams = gridParams

        val surfaceParams = binding.surfaceEmulation.layoutParams
        surfaceParams.width = if (gridActive) {
            (resources.displayMetrics.widthPixels * GRID_WIDTH_FRACTION).toInt()
        } else {
            android.widget.FrameLayout.LayoutParams.MATCH_PARENT
        }
        binding.surfaceEmulation.layoutParams = surfaceParams

        GbaHostBridge.setDesiredDevices(if (gridActive) (0..3).toSet() else emptySet())
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        // We purposely don't do anything here.
        // All work is done in surfaceChanged, which we are guaranteed to get even for surface creation.
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        Log.debug("[EmulationFragment] Surface changed. Resolution: $width x $height")
        NativeLibrary.SurfaceChanged(holder.surface)
        if (runWhenSurfaceIsValid) {
            runWithValidSurface()
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        Log.debug("[EmulationFragment] Surface destroyed.")
        NativeLibrary.SurfaceDestroyed()
        runWhenSurfaceIsValid = true
    }

    fun resetEmulation() {
        Log.debug("[EmulationFragment] Resetting emulation.")
        NativeLibrary.ResetEmulation()
    }

    fun stopEmulation() {
        Log.debug("[EmulationFragment] Stopping emulation.")
        NativeLibrary.StopEmulation()
    }

    /**
     * Select+Start: saves a resume state for this game, then stops. The next launch of the same
     * game boots from that state and deletes it.
     */
    fun saveExitStateAndStop() {
        if (!launchSystemMenu) {
            context?.let { saveExitState(it, gamePaths) }
        }
        stopEmulation()
    }

    private fun exitStatePath(): String? = context?.let { exitStatePath(it, gamePaths) }

    fun startConfiguringControls() {
        binding.doneControlConfig?.visibility = View.VISIBLE
        inputOverlay?.editMode = true
    }

    fun stopConfiguringControls() {
        binding.doneControlConfig?.visibility = View.GONE
        inputOverlay?.editMode = false
    }

    val isConfiguringControls: Boolean
        get() = inputOverlay != null && inputOverlay!!.isInEditMode

    private fun run(isActivityRecreated: Boolean) {
        if (isActivityRecreated) {
            if (NativeLibrary.IsUninitialized()) {
                loadPreviousTemporaryState = true
            } else {
                loadPreviousTemporaryState = false
                deleteFile(temporaryStateFilePath)
            }
        } else {
            Log.debug("[EmulationFragment] activity resumed or fresh start")
            loadPreviousTemporaryState = false
            // activity resumed without being killed or this is the first run
            deleteFile(temporaryStateFilePath)
        }

        // If the surface is set, run now. Otherwise, wait for it to get set.
        if (NativeLibrary.HasSurface()) {
            runWithValidSurface()
        } else {
            runWhenSurfaceIsValid = true
        }
    }

    private fun runWithValidSurface() {
        runWhenSurfaceIsValid = false
        if (NativeLibrary.IsUninitialized()) {
            NativeLibrary.SetIsBooting()
            val exitState = exitStatePath()?.takeIf { File(it).isFile }
            val emulationThread = Thread({
                // Don't load temporary saves when launching Netplay, this path can trigger
                // when a game starts due to orientation changes caused by a mismatch in menu
                // vs emulation activity orientations.
                val netplaySession = NetplayManager.activeSession
                if (loadPreviousTemporaryState && netplaySession?.isLaunching != true) {
                    Log.debug("[EmulationFragment] Starting emulation thread from previous state.")
                    val paths = requireNotNull(gamePaths) {
                        "Cannot start emulation without any game paths"
                    }
                    NativeLibrary.Run(paths, riivolution, temporaryStateFilePath, true)
                }
                if (launchSystemMenu) {
                    Log.debug("[EmulationFragment] Starting emulation thread for the Wii Menu.")
                    NativeLibrary.RunSystemMenu()
                } else if (netplaySession?.isLaunching == true) {
                    Log.debug("[EmulationFragment] Starting emulation thread for Netplay.")
                    val paths = requireNotNull(gamePaths) {
                        "Cannot start emulation without any game paths"
                    }
                    lifecycleScope.launch {
                        netplaySession.stopGame.first()
                        stopEmulation()
                    }
                    netplaySession
                        .desyncMessages
                        .onEach { Toast.makeText(requireContext(), it.message(requireContext()), Toast.LENGTH_SHORT).show() }
                        .launchIn(lifecycleScope)
                    NativeLibrary.RunNetPlay(
                        paths,
                        riivolution,
                        netplaySession.consumeBootSessionData()
                    )
                } else {
                    Log.debug("[EmulationFragment] Starting emulation thread.")
                    val paths = requireNotNull(gamePaths) {
                        "Cannot start emulation without any game paths"
                    }
                    if (exitState != null && !loadPreviousTemporaryState) {
                        Log.info("[EmulationFragment] Resuming from exit state $exitState")
                        NativeLibrary.Run(paths, riivolution, exitState, true)
                    } else {
                        NativeLibrary.Run(paths, riivolution)
                    }
                }
                EmulationActivity.stopIgnoringLaunchRequests()
            }, "NativeEmulation")
            emulationThread.start()
        } else {
            if (!EmulationActivity.hasUserPausedEmulation && !NativeLibrary.IsShowingAlertMessage()) {
                Log.debug("[EmulationFragment] Resuming emulation.")
                NativeLibrary.UnPauseEmulation()
            }
        }
    }

    fun saveTemporaryState() = NativeLibrary.SaveStateAs(temporaryStateFilePath)

    private val temporaryStateFilePath: String
        get() = "${requireContext().filesDir}${File.separator}temp.sav"

    companion object {
        // On the SD card when there is one: internal storage is nearly full on the Odin 3.
        private fun exitStatePath(context: Context, paths: Array<String>?): String? {
            if (paths.isNullOrEmpty()) return null
            val base = context.getExternalFilesDirs(null).filterNotNull().firstOrNull {
                runCatching { Environment.isExternalStorageRemovable(it) }.getOrDefault(false)
            } ?: context.filesDir
            val key = paths.joinToString("\n").hashCode().toUInt().toString(16)
            return "$base${File.separator}exit_states${File.separator}$key.sav"
        }

        /** Saves a resume state for the running game, loaded by its next launch. */
        @JvmStatic
        fun saveExitState(context: Context, paths: Array<String>?) {
            val path = exitStatePath(context, paths) ?: return
            if (!NativeLibrary.IsRunning() || NetplayManager.activeSession != null) return
            File(path).parentFile?.mkdirs()
            Log.info("[EmulationFragment] Saving exit state to $path")
            NativeLibrary.SaveStateAs(path)
        }

        private const val KEY_GAMEPATHS = "gamepaths"
        private const val KEY_RIIVOLUTION = "riivolution"
        private const val KEY_SYSTEM_MENU = "systemMenu"

        // Portion of the screen width kept for the GameCube view when the 2x2 grid shows.
        private const val GRID_WIDTH_FRACTION = 0.42f

        fun newInstance(
            gamePaths: Array<String>?, riivolution: Boolean, systemMenu: Boolean
        ): EmulationFragment {
            val args = Bundle()
            args.apply {
                putStringArray(KEY_GAMEPATHS, gamePaths)
                putBoolean(KEY_RIIVOLUTION, riivolution)
                putBoolean(KEY_SYSTEM_MENU, systemMenu)
            }
            val fragment = EmulationFragment()
            fragment.arguments = args
            return fragment
        }

        private fun deleteFile(path: String) {
            try {
                val file = File(path)
                if (file.exists() && !file.delete()) {
                    Log.error("[EmulationFragment] Failed to delete ${file.absolutePath}")
                }
            } catch (ignored: Exception) {
            }
        }
    }
}

private enum class GbaScreenMode {
    None,
    Grid,
    Single
}
