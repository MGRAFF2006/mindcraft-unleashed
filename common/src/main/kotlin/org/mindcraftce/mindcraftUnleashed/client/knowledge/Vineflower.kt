package org.mindcraftce.mindcraftUnleashed.client.knowledge

import org.jetbrains.java.decompiler.api.Decompiler
import org.jetbrains.java.decompiler.main.extern.IContextSource
import org.jetbrains.java.decompiler.main.extern.IFernflowerLogger
import org.jetbrains.java.decompiler.main.extern.IFernflowerPreferences
import org.jetbrains.java.decompiler.main.extern.IResultSaver
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.jar.Manifest

internal object Vineflower {

    // classes maps internal names (a/b/C, a/b/C$D) to bytecode, library resolves outside class refs
    fun decompile(classes: Map<String, ByteArray>, library: (String) -> ByteArray?, timeoutSeconds: Int): String {
        val out = StringBuilder()
        val input = object : IContextSource {
            override fun getName() = "input"
            override fun getEntries() = IContextSource.Entries(classes.keys.map { IContextSource.Entry.atBase(it) }, emptyList(), emptyList())
            override fun getInputStream(resource: String): InputStream? =
                classes[resource.removeSuffix(IContextSource.CLASS_SUFFIX)]?.let(::ByteArrayInputStream)

            override fun createOutputSink(saver: IResultSaver) = object : IContextSource.IOutputSink {
                override fun begin() {}
                override fun acceptClass(qualifiedName: String, fileName: String, content: String?, mapping: IntArray?) {
                    if (content != null) out.append(content)
                }
                override fun acceptDirectory(directory: String) {}
                override fun acceptOther(path: String) {}
                override fun close() {}
            }
        }
        val libs = object : IContextSource {
            override fun getName() = "libraries"
            override fun getEntries() = IContextSource.Entries.EMPTY
            override fun isLazy() = true
            override fun getInputStream(resource: String): InputStream? =
                library(resource.removeSuffix(IContextSource.CLASS_SUFFIX))?.let(::ByteArrayInputStream)
        }
        Decompiler.Builder()
            .inputs(input)
            .libraries(libs)
            .output(NoSaver)
            .logger(IFernflowerLogger.NO_OP)
            .option(IFernflowerPreferences.DECOMPILE_GENERIC_SIGNATURES, "1")
            .option(IFernflowerPreferences.REMOVE_SYNTHETIC, "1")
            .option(IFernflowerPreferences.INDENT_STRING, "    ")
            .option(IFernflowerPreferences.THREADS, "1")
            .option(IFernflowerPreferences.MAX_PROCESSING_METHOD, timeoutSeconds.toString())
            .build()
            .decompile()
        return out.toString()
    }

    private object NoSaver : IResultSaver {
        override fun saveFolder(path: String) {}
        override fun copyFile(source: String, path: String, entryName: String) {}
        override fun saveClassFile(path: String, qualifiedName: String, entryName: String, content: String, mapping: IntArray?) {}
        override fun createArchive(path: String, archiveName: String, manifest: Manifest?) {}
        override fun saveDirEntry(path: String, archiveName: String, entryName: String) {}
        override fun copyEntry(source: String, path: String, archiveName: String, entry: String) {}
        override fun saveClassEntry(path: String, archiveName: String, qualifiedName: String, entryName: String, content: String) {}
        override fun closeArchive(path: String, archiveName: String) {}
    }
}
