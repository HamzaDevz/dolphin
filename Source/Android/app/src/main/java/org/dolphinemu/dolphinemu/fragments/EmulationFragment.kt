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
import org.dolphinemu.dolphinemu.features.dualscreen.GbaLinkSettings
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

        view.post { updateOverlaySurfacePosition() }
        view.post { applyGbaScreenMode() }
    }

    override fun onDestroyView() {
        gridHandler.removeCallbacks(gridTicker)
        GbaInputFocusManager.reset()
        super.onDestroyView()
        _binding = null
    }

    private fun updateOverlaySurfacePosition() {
        val overlay = inputOverlay ?: return
        val surfaceView = binding.surfaceEmulation

        val overlayX = overlay.left
        val overlayY = overlay.top
        overlay.setSurfacePosition(
            Rect(
                surfaceView.left - overlayX,
                surfaceView.top - overlayY,
                surfaceView.right - overlayX,
                surfaceView.bottom - overlayY
            )
        )
    }

    override fun onResume() {
        super.onResume()
        if (NativeLibrary.IsGameMetadataValid()) {
            inputOverlay?.refreshControls()
        }
        updateSurfaceLayout()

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

    private fun updateSurfaceLayout() {
        val spacer = _binding?.overlaySpacer ?: return
        val config = resources.configuration
        if (config.screenWidthDp == 0 || config.screenHeightDp == 0) return

        val screenRatio = config.screenWidthDp.toFloat() / config.screenHeightDp
        spacer.visibility = if (screenRatio <= 4f / 6f) View.VISIBLE else View.GONE
    }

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

    private val gridHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val gridTicker = object : Runnable {
        override fun run() {
            arrangeGbaGrid()
            gridHandler.postDelayed(this, GRID_REFRESH_MS)
        }
    }
    private var gridLayoutKey = ""

    private fun applyGbaScreenMode() {
        val binding = _binding ?: return
        val gridActive = gbaScreenMode == GbaScreenMode.Grid

        binding.surfaceGbaScreen.isVisible = gbaScreenMode == GbaScreenMode.Single
        binding.surfaceGbaScreen.setInputFocusEnabled(gbaScreenMode == GbaScreenMode.Single)

        gridHandler.removeCallbacks(gridTicker)
        gridLayoutKey = ""
        if (gridActive) {
            gridHandler.post(gridTicker)
        } else {
            binding.layoutGbaGrid.isVisible = false
            setGameSurfaceSize(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT
            )
            GbaHostBridge.setDesiredDevices(emptySet())
        }
    }

    private fun setGameSurfaceSize(width: Int, height: Int) {
        val params = binding.surfaceEmulation.layoutParams
        if (params.width == width && params.height == height)
            return
        params.width = width
        params.height = height
        binding.surfaceEmulation.layoutParams = params
    }

    // The game keeps the largest 4:3 area the screen allows; the Game Boy screens of the players
    // whose gamepad has joined stack beside it (below it in portrait). Nobody joined, no screen.
    private fun arrangeGbaGrid() {
        val binding = _binding ?: return
        if (gbaScreenMode != GbaScreenMode.Grid || !NativeLibrary.IsRunning())
            return
        // Only a GameCube game that plugs an emulated GBA in a port shows Game Boy screens.
        if (NativeLibrary.IsEmulatingWii() || !GbaLinkSettings.hasAnyEmulatedGbaPortConfigured()) {
            GbaInputFocusManager.reset()
            if (gridLayoutKey != NO_GBA_LAYOUT) {
                gridLayoutKey = NO_GBA_LAYOUT
                GbaHostBridge.setDesiredDevices(emptySet())
                binding.layoutGbaGrid.isVisible = false
                val match = android.widget.FrameLayout.LayoutParams.MATCH_PARENT
                setGameSurfaceSize(match, match)
            }
            return
        }
        val gridViews = listOf(
            binding.gbaGridView0,
            binding.gbaGridView1,
            binding.gbaGridView2,
            binding.gbaGridView3
        )
        // The GBA pads only exist once the game runs, so the screens bind to them here.
        gridViews.forEachIndexed { index, view ->
            view.setDisplayedDevice(index)
            InputOverrider.setGbaInputEnabled(index, true)
        }

        val active = (0..3).filter {
            GbaHostBridge.infoFor(it) != null && NativeLibrary.nativeHasGamepadPlayer(it)
        }
        val width = binding.root.width
        val height = binding.root.height
        if (width <= 0 || height <= 0)
            return
        val key = "$active ${width}x$height"
        if (key == gridLayoutKey)
            return
        gridLayoutKey = key

        GbaHostBridge.setDesiredDevices(active.toSet())
        val match = android.widget.FrameLayout.LayoutParams.MATCH_PARENT
        if (active.isEmpty()) {
            binding.layoutGbaGrid.isVisible = false
            setGameSurfaceSize(match, match)
            return
        }

        val landscape = width >= height
        val count = active.size
        val bandSize: Int
        val screenWidth: Int
        if (landscape) {
            bandSize = maxOf(width - height * 4 / 3, width / 4)
            screenWidth = minOf(bandSize, height / count * 3 / 2)
        } else {
            bandSize = maxOf(height - width * 3 / 4, height / 4)
            screenWidth = minOf(width / count, bandSize * 3 / 2)
        }
        val screenHeight = screenWidth * 2 / 3
        val orientation = if (landscape) android.widget.LinearLayout.VERTICAL
                          else android.widget.LinearLayout.HORIZONTAL

        val container = binding.layoutGbaGrid
        container.orientation = orientation
        container.gravity = android.view.Gravity.CENTER
        val gridParams = container.layoutParams
        gridParams.width = if (landscape) bandSize else match
        gridParams.height = if (landscape) match else bandSize
        (gridParams as? android.widget.FrameLayout.LayoutParams)?.gravity =
            if (landscape) android.view.Gravity.END else android.view.Gravity.BOTTOM
        container.layoutParams = gridParams
        // The 2x2 layout nests the screens two by two; laying both groups out like the outer
        // band lines the four screens up without moving them to another parent.
        for (i in 0 until container.childCount) {
            val group = container.getChildAt(i) as? android.widget.LinearLayout ?: continue
            group.orientation = orientation
            group.gravity = android.view.Gravity.CENTER
            group.layoutParams = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
            )
            group.isVisible = (0 until group.childCount).any {
                gridViews.indexOf(group.getChildAt(it)) in active
            }
        }
        gridViews.forEachIndexed { index, view ->
            view.isVisible = index in active
            view.layoutParams = android.widget.LinearLayout.LayoutParams(screenWidth, screenHeight)
        }
        container.isVisible = true

        if (landscape)
            setGameSurfaceSize(width - bandSize, match)
        else
            setGameSurfaceSize(match, height - bandSize)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        // We purposely don't do anything here.
        // All work is done in surfaceChanged, which we are guaranteed to get even for surface creation.
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        Log.debug("[EmulationFragment] Surface changed. Resolution: $width x $height")
        NativeLibrary.SurfaceChanged(holder.surface)
        updateOverlaySurfacePosition()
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
            EmulationActivity.emulationThread = emulationThread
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

        // How often the Game Boy screens follow the gamepads joining or leaving the game.
        private const val GRID_REFRESH_MS = 1000L
        private const val NO_GBA_LAYOUT = "no GBA"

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
