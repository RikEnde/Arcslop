// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.desktop

import arcslop.archimedes.ArcKey
import arcslop.archimedes.ArcModel
import arcslop.archimedes.HardDisc
import arcslop.archimedes.FloppyDisc
import arcslop.debugger.DebuggerWindow
import arcslop.devkit.Swis
import arcslop.devkit.BuildError
import java.awt.BorderLayout
import java.awt.FileDialog
import java.awt.Frame
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.event.ActionEvent
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.InputEvent
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.io.File
import java.io.IOException
import javax.swing.JCheckBoxMenuItem
import javax.swing.JFrame
import javax.swing.JMenu
import javax.swing.JMenuBar
import javax.swing.JMenuItem
import javax.swing.JRadioButtonMenuItem
import javax.swing.ButtonGroup
import javax.swing.JOptionPane
import javax.swing.KeyStroke
import javax.swing.SwingUtilities
import javax.swing.Timer

/** The main window: the picture, the menus, and the host keyboard and mouse. */
class EmulatorWindow(private val roms: Roms, private val options: Options) {
    private val frame = JFrame(TITLE)
    private val emulator: Emulator
    private val panel: ScreenPanel
    private val discNames = arrayOfNulls<String>(2)
    private val writeProtectItems = arrayOfNulls<JCheckBoxMenuItem>(2)
    @Volatile private var leds = 0
    @Volatile private var discMotor = false
    @Volatile private var paused = false
    private val pauseItem = JCheckBoxMenuItem("Pause")
    /** For games that read the mouse's movement: see [ScreenPanel.captureMouse]. */
    private val captureItem = JCheckBoxMenuItem("Capture Mouse")
    /** The model running now; --ram only applies to the one it started as. */
    @Volatile private var model = options.model
    private var ramSize = options.ramSize
    /** The hard disc, once a model that has one has needed it. */
    private var hardDisc: HardDisc? = null
    private var hardDiscLoaded = false
    private val shortcut = Toolkit.getDefaultToolkit().menuShortcutKeyMaskEx
    private val isMac = System.getProperty("os.name").lowercase().startsWith("mac")
    private val debuggerWindowLazy = lazy {
        DebuggerWindow(emulator.debugTarget, "Arcslop Debugger", Swis::name, AppIcon::install).also { it.labels = labels }
    }
    private val debuggerWindow by debuggerWindowLazy

    /** Names for the debugger: the vectors and chips, and the labels of the program run last. */
    @Volatile private var labels: Map<Int, String> = debuggerLabels()

    init {
        emulator = Emulator(
            newMachine = machineMaker(model, ramSize),
            cmosFile = options.cmosFile,
            soundEnabled = options.sound,
            hardDisc = hardDiscFor(model),
            hardDiscFile = options.hardDiscFile,
            listener = object : Emulator.Listener {
                override fun frameReady(frameCount: Long) = panelRepaint()
                override fun stopped(error: Throwable) = SwingUtilities.invokeLater {
                    JOptionPane.showMessageDialog(frame, "The emulator stopped: ${error.message}", TITLE, JOptionPane.ERROR_MESSAGE)
                }
                override fun ledsChanged(leds: Int) {
                    this@EmulatorWindow.leds = leds
                    updateTitle()
                }
                override fun discMotorChanged(on: Boolean) {
                    discMotor = on
                    updateTitle()
                }
                override fun discSaveFailed(drive: Int, file: File, error: IOException) = SwingUtilities.invokeLater {
                    JOptionPane.showMessageDialog(frame, "Couldn't save drive $drive to ${file.path}: ${error.message}", TITLE, JOptionPane.ERROR_MESSAGE)
                }
                override fun debuggerStopped() {
                    SwingUtilities.invokeLater { debuggerWindow.show() }
                }
                override fun pausedChanged(paused: Boolean) {
                    this@EmulatorWindow.paused = paused
                    SwingUtilities.invokeLater { pauseItem.isSelected = paused }
                    updateTitle()
                }
            },
        )
        panel = ScreenPanel(emulator) { captured ->
            SwingUtilities.invokeLater { captureItem.isSelected = captured }
            updateTitle()
        }
        panel.scale = options.scale
        for ((drive, file) in options.discs.withIndex()) if (file != null) insertDisc(drive, file)
        options.run?.let { runProgram(it, options.breakpoints) }
        options.typeText?.let { text ->
            breakpoints(options.breakpoints, emptyMap())?.let { emulator.typeAtCommandLine(text, it) }
        }
        if (options.run == null && options.typeText == null) {
            breakpoints(options.breakpoints, emptyMap())?.forEach { emulator.setBreakpoint(it, true) }
        }
    }

    private fun panelRepaint() = panel.repaint()

    private fun machineMaker(model: ArcModel, ramSize: Int?) = { cmos: ByteArray? -> roms.newMachine(model, ramSize, cmos) }

    /** The hard disc for [model], loaded from its file the first time a model needs it. */
    private fun hardDiscFor(model: ArcModel): HardDisc? {
        if (!options.copy(model = model).hasHardDisc) return null
        if (!hardDiscLoaded) {
            hardDiscLoaded = true
            hardDisc = options.hardDiscFile?.let { file ->
                try {
                    HardDiscFile.load(file)
                } catch (e: IOException) {
                    JOptionPane.showMessageDialog(null, "No hard disc: ${e.message}", TITLE, JOptionPane.WARNING_MESSAGE)
                    null
                }
            }
        }
        return hardDisc
    }

    /** Switch off and start again as [newModel], with its own RAM. */
    private fun changeModel(newModel: ArcModel) {
        if (newModel == model && ramSize == null) return
        model = newModel
        ramSize = null
        emulator.changeMachine(machineMaker(newModel, null), hardDiscFor(newModel))
        updateTitle()
    }

    fun show() {
        AppIcon.install(frame)
        frame.defaultCloseOperation = JFrame.DO_NOTHING_ON_CLOSE
        frame.jMenuBar = menus()
        frame.contentPane.add(panel, BorderLayout.CENTER)
        frame.addWindowListener(object : WindowAdapter() {
            override fun windowClosing(e: WindowEvent) = quit()
            override fun windowDeactivated(e: WindowEvent) {
                panel.releaseMouse()
                emulator.releaseAll()
            }
        })
        panel.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) = key(e, down = true)
            override fun keyReleased(e: KeyEvent) = key(e, down = false)
        })
        panel.addFocusListener(object : FocusAdapter() {
            override fun focusLost(e: FocusEvent) = emulator.releaseAll()
        })
        frame.pack()
        frame.setLocationRelativeTo(null)
        frame.isVisible = true
        panel.requestFocusInWindow()
        emulator.start()
        updateTitle()
        // Repaint even when no frames come, such as while paused.
        Timer(200) { panel.repaint() }.start()
    }

    private fun key(e: KeyEvent, down: Boolean) {
        // Leave menu shortcuts (Cmd on a Mac) to the menus.
        if (isMac && e.modifiersEx and InputEvent.META_DOWN_MASK != 0) return
        if (e.keyCode == KeyEvent.VK_META) return
        val key = KeyMapping.map(e) ?: return
        e.consume()
        if (down) emulator.press(key) else emulator.release(key)
    }

    private fun menus(): JMenuBar {
        val bar = JMenuBar()
        val machine = JMenu("Machine")
        pauseItem.accelerator = KeyStroke.getKeyStroke(KeyEvent.VK_P, if (isMac) shortcut else shortcut or InputEvent.SHIFT_DOWN_MASK)
        pauseItem.addActionListener { emulator.paused = pauseItem.isSelected }
        machine.add(pauseItem)
        machine.add(item("Reset", KeyStroke.getKeyStroke(KeyEvent.VK_R, shortcut or InputEvent.SHIFT_DOWN_MASK)) { emulator.reset() })
        machine.add(item("Power Cycle") { emulator.powerCycle() })
        val models = JMenu("Restart As")
        val group = ButtonGroup()
        for (m in ArcModel.entries) {
            val modelItem = JRadioButtonMenuItem(m.title + if (m == ArcModel.DEFAULT) " (default)" else "", m == model)
            modelItem.addActionListener { changeModel(m) }
            group.add(modelItem)
            models.add(modelItem)
        }
        machine.add(models)
        machine.addSeparator()
        captureItem.accelerator = KeyStroke.getKeyStroke(KeyEvent.VK_M, if (isMac) shortcut else shortcut or InputEvent.SHIFT_DOWN_MASK)
        captureItem.addActionListener { if (captureItem.isSelected) panel.captureMouse() else panel.releaseMouse() }
        machine.add(captureItem)
        val sound = JCheckBoxMenuItem("Sound", options.sound)
        sound.isEnabled = options.sound
        sound.addActionListener { emulator.volume = if (sound.isSelected) 1f else 0f }
        machine.add(sound)
        if (!isMac) {
            machine.addSeparator()
            machine.add(item("Quit") { quit() })
        }
        bar.add(machine)

        val edit = JMenu("Edit")
        edit.add(item("Paste as Typing", KeyStroke.getKeyStroke(KeyEvent.VK_V, shortcut)) { pasteAsTyping() })
        bar.add(edit)

        val discs = JMenu("Disc")
        discs.add(item("Run Program...", KeyStroke.getKeyStroke(KeyEvent.VK_R, shortcut)) { chooseProgram() })
        discs.addSeparator()
        for (drive in 0..1) {
            val menu = JMenu("Drive $drive")
            menu.add(item("Insert Disc...", if (drive == 0) KeyStroke.getKeyStroke(KeyEvent.VK_D, shortcut) else null) { chooseDisc(drive) })
            menu.add(item("New Blank Disc") {
                emulator.insertDisc(drive, FloppyDisc.blank(), null)
                discNames[drive] = "blank"
                updateTitle()
            })
            menu.add(item("Eject") {
                emulator.ejectDisc(drive)
                discNames[drive] = null
                updateTitle()
            })
            menu.add(item("Save Disc As...") { saveDiscAs(drive) })
            val protect = JCheckBoxMenuItem("Write Protect")
            protect.addActionListener { emulator.setWriteProtected(drive, protect.isSelected) }
            writeProtectItems[drive] = protect
            menu.add(protect)
            discs.add(menu)
        }
        bar.add(discs)

        val debug = JMenu("Debug")
        // Cmd+D is Insert Disc, so the debugger has B.
        debug.add(item("Debugger...", KeyStroke.getKeyStroke(KeyEvent.VK_B, if (isMac) shortcut else shortcut or InputEvent.SHIFT_DOWN_MASK)) {
            debuggerWindow.show()
        })
        debug.add(item("Break into Debugger") {
            emulator.debugTarget.debugPause()
            debuggerWindow.show()
        })
        bar.add(debug)

        val keys = JMenu("Keys")
        for (key in listOf(ArcKey.BREAK, ArcKey.PRINT, ArcKey.SCROLL_LOCK, ArcKey.INSERT, ArcKey.COPY, ArcKey.F11, ArcKey.F12)) {
            keys.add(item(key.label) { tap(key) })
        }
        keys.add(item("Ctrl+Break") { tap(ArcKey.CTRL, ArcKey.BREAK) })
        bar.add(keys)

        val view = JMenu("View")
        for (scale in listOf(1.0, 1.5, 2.0)) {
            view.add(item("Size ×${if (scale % 1.0 == 0.0) scale.toInt().toString() else scale.toString()}") {
                panel.scale = scale
                frame.pack()
            })
        }
        bar.add(view)
        return bar
    }

    /** Press [keys] together for a moment, for keys a host keyboard lacks. */
    private fun tap(vararg keys: ArcKey) {
        for (key in keys) emulator.press(key)
        Timer(100) { for (key in keys.reversed()) emulator.release(key) }.apply {
            isRepeats = false
            start()
        }
    }

    private fun item(name: String, accelerator: KeyStroke? = null, action: (ActionEvent) -> Unit): JMenuItem {
        val item = JMenuItem(name)
        if (accelerator != null) item.accelerator = accelerator
        item.addActionListener(action)
        return item
    }

    private fun chooseDisc(drive: Int) {
        val dialog = FileDialog(frame as Frame, "Insert a disc in drive $drive", FileDialog.LOAD)
        dialog.directory = defaultDiscDirectory().path
        dialog.isVisible = true
        val name = dialog.file ?: return
        insertDisc(drive, File(dialog.directory, name))
    }

    /** Types the clipboard's text; characters the Archimedes can't type are skipped. */
    private fun pasteAsTyping() {
        val text = try {
            Toolkit.getDefaultToolkit().systemClipboard.getData(DataFlavor.stringFlavor) as? String
        } catch (e: Exception) {
            null
        } ?: return
        emulator.type(text)
    }

    private fun chooseProgram() {
        val dialog = FileDialog(frame as Frame, "Run a BASIC or assembler source", FileDialog.LOAD)
        dialog.directory = defaultProgramDirectory().path
        dialog.isVisible = true
        val name = dialog.file ?: return
        runProgram(File(dialog.directory, name))
    }

    /** The addresses of `--break` [texts], or null after telling the user one is wrong. */
    private fun breakpoints(texts: List<String>, programLabels: Map<String, Int>): List<Int>? = try {
        resolveBreakpoints(texts, programLabels)
    } catch (e: IllegalArgumentException) {
        JOptionPane.showMessageDialog(frame, e.message, TITLE, JOptionPane.ERROR_MESSAGE)
        null
    }

    /**
     * Builds [file] onto a disc in drive 0, and runs it from the command line,
     * stopping at [breakTexts] (hex, or the program's labels).
     */
    private fun runProgram(file: File, breakTexts: List<String> = emptyList()) {
        try {
            val built = ProgramDisc.build(file)
            val breakpoints = breakpoints(breakTexts, built.labels) ?: return
            labels = debuggerLabels(built.labels)
            if (debuggerWindowLazy.isInitialized()) debuggerWindow.labels = labels
            emulator.insertDisc(0, built.disc, null)
            discNames[0] = file.name
            writeProtectItems[0]?.isSelected = false
            updateTitle()
            emulator.typeAtCommandLine(built.program.runCommand + "\n", breakpoints)
        } catch (e: BuildError) {
            JOptionPane.showMessageDialog(frame, e.message, TITLE, JOptionPane.ERROR_MESSAGE)
        }
    }

    private fun insertDisc(drive: Int, file: File) {
        if (ProgramDisc.isSource(file)) {
            try {
                emulator.insertDisc(drive, ProgramDisc.build(file).disc, null)
                discNames[drive] = file.name
                writeProtectItems[drive]?.isSelected = false
                updateTitle()
            } catch (e: BuildError) {
                JOptionPane.showMessageDialog(frame, e.message, TITLE, JOptionPane.ERROR_MESSAGE)
            }
            return
        }
        try {
            val disc = FloppyDisc.fromImage(file.readBytes())
            val writable = file.canWrite()
            disc.writeProtected = !writable
            emulator.insertDisc(drive, disc, if (writable) file else null)
            discNames[drive] = file.name
            writeProtectItems[drive]?.isSelected = !writable
            updateTitle()
        } catch (e: Exception) {
            JOptionPane.showMessageDialog(frame, "Couldn't load ${file.name}: ${e.message}", TITLE, JOptionPane.ERROR_MESSAGE)
        }
    }

    private fun saveDiscAs(drive: Int) {
        val dialog = FileDialog(frame as Frame, "Save drive $drive as", FileDialog.SAVE)
        dialog.directory = defaultDiscDirectory().path
        dialog.file = "disc.adf"
        dialog.isVisible = true
        val name = dialog.file ?: return
        val file = File(dialog.directory, name)
        emulator.saveDiscAs(drive, file) { error ->
            SwingUtilities.invokeLater {
                if (error != null) {
                    JOptionPane.showMessageDialog(frame, "Couldn't save: ${error.message}", TITLE, JOptionPane.ERROR_MESSAGE)
                } else {
                    discNames[drive] = file.name
                    updateTitle()
                }
            }
        }
    }

    private fun updateTitle() = SwingUtilities.invokeLater {
        val parts = mutableListOf(TITLE, model.title)
        for (drive in 0..1) discNames[drive]?.let { parts += ":$drive $it" }
        if (leds and 1 != 0) parts += "[CAPS]"
        if (discMotor) parts += "[DISC]"
        if (paused) parts += "[PAUSED]"
        if (panel.captured) parts += "(${if (isMac) "Cmd+M" else "Ctrl+Shift+M"} releases the mouse)"
        frame.title = parts.joinToString(" ")
    }

    private fun quit() {
        emulator.stop()
        frame.dispose()
        System.exit(0)
    }

    companion object {
        const val TITLE = "Arcslop"
    }
}
