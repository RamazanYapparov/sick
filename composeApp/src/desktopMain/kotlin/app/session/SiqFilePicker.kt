package app.session

import app.i18n.language
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import java.awt.FileDialog
import java.awt.Frame
import java.io.FilenameFilter
import java.nio.file.Path
import javax.swing.JFileChooser
import javax.swing.filechooser.FileNameExtensionFilter

private val pickerTitle get() = language.text("Загрузить пакет SIQ", "Load SIQ pack")
private val siqFilter get() = language.text("Файлы SIQ (*.siq)", "SIQ files (*.siq)")

private sealed interface PickError {
    data object Cancelled : PickError
    data object Unavailable : PickError
}

fun pickSiqFile(): Path? {
    val os = System.getProperty("os.name").lowercase()
    return when {
        os.contains("mac") -> pickMac()
        os.contains("win") -> pickWindows()
        else -> pickLinux()
    }
}

private fun pickMac(): Path? {
    val dialog = FileDialog(null as Frame?, pickerTitle, FileDialog.LOAD).apply {
        filenameFilter = FilenameFilter { _, name -> name.endsWith(".siq", ignoreCase = true) }
    }
    dialog.isVisible = true
    val dir = dialog.directory ?: return null
    val file = dialog.file ?: return null
    return Path.of(dir, file)
}

private fun pickWindows(): Path? {
    val script = """
        Add-Type -AssemblyName System.Windows.Forms
        ${'$'}d = New-Object System.Windows.Forms.OpenFileDialog
        ${'$'}d.Filter = '$siqFilter|*.siq'
        ${'$'}d.Title = '$pickerTitle'
        if (${'$'}d.ShowDialog() -eq [System.Windows.Forms.DialogResult]::OK) { Write-Output ${'$'}d.FileName }
    """.trimIndent()
    return try {
        val proc = ProcessBuilder("powershell", "-NonInteractive", "-Command", script)
            .redirectErrorStream(true)
            .start()
        val output = proc.inputStream.bufferedReader().readText().trim()
        proc.waitFor()
        if (output.isBlank()) null else Path.of(output)
    } catch (_: Exception) {
        null
    }
}

private fun pickLinux(): Path? {
    for (attempt in listOf(::tryKdialog, ::tryZenity)) {
        when (val r = attempt()) {
            is Either.Right -> return r.value
            is Either.Left -> when (r.value) {
                PickError.Cancelled -> return null
                PickError.Unavailable -> continue
            }
        }
    }
    return pickSwing()
}

private fun tryKdialog(): Either<PickError, Path> {
    return try {
        val proc = ProcessBuilder("kdialog", "--title", pickerTitle, "--getopenfilename", ".", siqFilter)
            .redirectErrorStream(false)
            .start()
        val output = proc.inputStream.bufferedReader().readText().trim()
        val exit = proc.waitFor()
        if (exit == 0 && output.isNotBlank()) Path.of(output).right() else PickError.Cancelled.left()
    } catch (_: Exception) {
        PickError.Unavailable.left()
    }
}

private fun tryZenity(): Either<PickError, Path> {
    return try {
        val proc = ProcessBuilder("zenity", "--file-selection", "--title=$pickerTitle", "--file-filter=$siqFilter | *.siq")
            .redirectErrorStream(false)
            .start()
        val output = proc.inputStream.bufferedReader().readText().trim()
        val exit = proc.waitFor()
        if (exit == 0 && output.isNotBlank()) Path.of(output).right() else PickError.Cancelled.left()
    } catch (_: Exception) {
        PickError.Unavailable.left()
    }
}

private fun pickSwing(): Path? {
    val chooser = JFileChooser().apply {
        dialogTitle = pickerTitle
        approveButtonText = language.text("Открыть", "Open")
        fileFilter = FileNameExtensionFilter(siqFilter, "siq")
    }
    val result = chooser.showOpenDialog(null)
    if (result != JFileChooser.APPROVE_OPTION) return null
    return chooser.selectedFile?.toPath()
}
