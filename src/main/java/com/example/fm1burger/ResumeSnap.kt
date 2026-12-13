package com.example.fm1burger

import java.io.File

/**
 * 4.15 NEW / RESUME: the work of the page (project, synth, ambient, guitars) kept in files/resume when NEW empties the
 * page, so RESUME can bring it back without leaving the app. The sounds themselves stay in the app's storage (NEW only
 * takes them off the lanes); the song parts Q1-Q6 and the library are not part of it.
 */
object ResumeSnap {
    private val FILES = listOf("project.json", "synth.json", "ambient.json", "guitars.json")

    private fun dir(filesDir: File) = File(filesDir, "resume")

    fun has(filesDir: File): Boolean = File(dir(filesDir), "project.json").exists()

    /** What is on disk now (the caller saved the session first) becomes the thing RESUME brings back. */
    fun take(filesDir: File) {
        val d = dir(filesDir)
        d.mkdirs()
        for (n in FILES) {
            val src = File(filesDir, n)
            val dst = File(d, n)
            if (src.exists()) src.copyTo(dst, overwrite = true) else dst.delete()
        }
    }

    /** The kept files' text, by name (null: that file was not there). */
    fun read(filesDir: File): Map<String, String?> {
        val d = dir(filesDir)
        return FILES.associateWith { n -> File(d, n).let { if (it.exists()) it.readText() else null } }
    }

    /** Puts kept files back where the app saves them. */
    fun write(filesDir: File, kept: Map<String, String?>) {
        for ((n, text) in kept) {
            val dst = File(filesDir, n)
            if (text != null) dst.writeText(text) else dst.delete()
        }
    }
}
