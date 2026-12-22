package com.vintagecam.app.camera

import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/**
 * Compiles and links the viewfinder's GLSL with the Khronos reference compiler (glslangValidator),
 * so a typo in a shader fails the build instead of turning the viewfinder black on the phone.
 * A phone's driver is stricter or looser in places, so this is a floor, not a guarantee.
 *
 * Skipped when glslangValidator is not installed, unless REQUIRE_GLSLANG=1 (set on CI, which
 * installs it). GLSLANG_VALIDATOR may point at the binary.
 */
class ShaderCompileTest {

    @Test
    fun viewfinderProgramCompilesAndLinks() {
        link("viewfinder", GlViewfinder.VERTEX_SHADER, GlViewfinder.FRAGMENT_SHADER)
    }

    @Test
    fun blurProgramCompilesAndLinks() {
        link("blur", GlViewfinder.BLUR_VERTEX_SHADER, GlViewfinder.BLUR_FRAGMENT_SHADER)
    }

    @Test
    fun captureProgramCompilesAndLinks() {
        link("capture", CaptureGlRenderer.CAPTURE_VERTEX_SHADER, CaptureGlRenderer.CAPTURE_FRAGMENT_SHADER)
    }

    private fun link(name: String, vertex: String, fragment: String) {
        val tool = validator()
        if (tool == null) {
            check(System.getenv("REQUIRE_GLSLANG") != "1") { "REQUIRE_GLSLANG=1 but glslangValidator was not found" }
            assumeTrue("glslangValidator not installed: shader check skipped", false)
            return
        }
        val dir = Files.createTempDirectory("shaders").toFile()
        try {
            // The stage comes from the file extension; "-l" also links the pair, so the
            // vertex outputs must match the fragment inputs.
            val vs = File(dir, "$name.vert").apply { writeText(vertex) }
            val fs = File(dir, "$name.frag").apply { writeText(fragment) }
            val p = ProcessBuilder(tool, "-l", vs.path, fs.path).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            check(p.waitFor(60, TimeUnit.SECONDS)) { "glslangValidator timed out" }
            assertEquals("glslangValidator on the $name program:\n$out", 0, p.exitValue())
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun validator(): String? {
        System.getenv("GLSLANG_VALIDATOR")?.takeIf { File(it).canExecute() }?.let { return it }
        val names = listOf("glslangValidator", "glslangValidator.exe")
        return System.getenv("PATH").orEmpty().split(File.pathSeparatorChar).asSequence()
            .flatMap { dir -> names.asSequence().map { File(dir, it) } }
            .firstOrNull { it.isFile && it.canExecute() }?.path
    }
}
