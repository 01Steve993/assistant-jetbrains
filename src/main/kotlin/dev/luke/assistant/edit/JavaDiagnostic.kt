package dev.luke.assistant

import com.sun.source.util.JavacTask
import java.io.StringWriter
import java.net.URI
import javax.tools.Diagnostic
import javax.tools.DiagnosticCollector
import javax.tools.JavaFileObject
import javax.tools.SimpleJavaFileObject
import javax.tools.StandardLocation
import javax.tools.JavaCompiler

// Only analyze small, fully inspected sources. No project classpath, processors, generation or execution.
internal fun javaDiagnostic(proposal: Proposal, sources: Collection<Source>): String? {
    val changes = proposal.files.filter { it.path.endsWith(".java") }
    if (changes.isEmpty() || changes.any { it.op != Operation.MODIFY }) return null
    val inspected = sources.filter { it.path.endsWith(".java") && it.ranges.singleOrNull() == it.target.snap.text.indices }
    if (inspected.size > 12 || changes.any { change -> inspected.none { it.path == change.path } }) return null
    val original = inspected.associate { it.path to it.target.snap.text }
    val revised = original + changes.associate { it.path to it.content(it.pending) }
    if (original.values.sumOf { it.length } > 65536 || revised.values.sumOf { it.length } > 65536) return null
    // Android Studio's custom system class loader can return null from ToolProvider even with jdk.compiler.
    val compiler = java.util.ServiceLoader.load(ModuleLayer.boot(), JavaCompiler::class.java).stream()
        .filter { it.type().module.name == "jdk.compiler" }.findFirst().orElse(null)?.get() ?: return null

    fun check(text: Map<String, String>): Diagnostic<out JavaFileObject>? {
        val inputs = inspected.map { src ->
            val uri = URI("mem", null, "/${src.id}/${src.path.substringAfterLast('/')}", null)
            object : SimpleJavaFileObject(uri, JavaFileObject.Kind.SOURCE) {
                override fun getCharContent(ignoreEncodingErrors: Boolean) = text.getValue(src.path)
            }
        }
        val diagnostics = DiagnosticCollector<JavaFileObject>()
        compiler.getStandardFileManager(diagnostics, null, null).use { manager ->
            manager.setLocation(StandardLocation.CLASS_PATH, emptyList())
            manager.setLocation(StandardLocation.SOURCE_PATH, emptyList())
            val options = listOf("-proc:none", "-implicit:none", "-Xmaxerrs", "1")
            val task = compiler.getTask(StringWriter(), manager, diagnostics, options, null, inputs) as JavacTask
            task.analyze()
        }
        return diagnostics.diagnostics.firstOrNull { it.kind == Diagnostic.Kind.ERROR }
    }

    val error = check(revised) ?: return null
    if (error.code == "compiler.err.doesnt.exist" || check(original) != null) return null
    val uri = error.source?.toUri() ?: return null
    val source = inspected.firstOrNull { uri.path == "/${it.id}/${it.path.substringAfterLast('/')}" } ?: return null
    val location = "${source.id}:${error.lineNumber} (${error.code})"
    if (!error.code.startsWith("compiler.err.cant.resolve")) return location

    // A missing project classpath is inconclusive. Require an unambiguous java.base import
    // that makes the entire revised set type-check in memory, without editing the proposal.
    val text = revised.getValue(source.path)
    val pos = error.position.toInt().takeIf { it in text.indices } ?: return null
    val name = Regex("""[A-Z][a-zA-Z0-9_]*\b""").matchAt(text, pos)?.value ?: return null
    val base = String::class.java.module
    val pkg = base.packages.asSequence().filter { base.isExported(it) }.singleOrNull {
        base.getResourceAsStream("${it.replace('.', '/')}/$name.class")?.use { true } == true
    } ?: return null
    val declaration = Regex("""(?m)^\s*package\s+[\w.]+\s*;""").find(codeOnly(text, "java"))
    val start = declaration?.range?.last?.plus(1) ?: 0
    val candidate = text.take(start) + "\nimport $pkg.$name;\n" + text.drop(start)
    if (check(revised + (source.path to candidate)) != null) return null
    return "$location missing import $pkg.$name"
}
