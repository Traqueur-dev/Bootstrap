package fr.traqueur.bootstrap.gradle

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.File
import java.util.zip.ZipFile

/** What the validation needs from a class file: hierarchy, methods and referenced classes. */
internal class ClassInfo(
    /** Internal name (`com/example/App`). */
    val name: String,
    val access: Int,
    val superName: String?,
    val interfaces: List<String>,
    val methods: List<MethodInfo>,
    /** Internal names of every class referenced by the constant pool or by a member descriptor. */
    val references: Set<String>,
) {
    val isPublic get() = access and ACC_PUBLIC != 0
    val isInterface get() = access and ACC_INTERFACE != 0
    val isAbstract get() = access and ACC_ABSTRACT != 0

    fun method(name: String, descriptor: String) = methods.firstOrNull { it.name == name && it.descriptor == descriptor }

    companion object {
        const val ACC_PUBLIC = 0x0001
        const val ACC_STATIC = 0x0008
        const val ACC_INTERFACE = 0x0200
        const val ACC_ABSTRACT = 0x0400
    }
}

internal class MethodInfo(val access: Int, val name: String, val descriptor: String) {
    val isPublic get() = access and ClassInfo.ACC_PUBLIC != 0
    val isStatic get() = access and ClassInfo.ACC_STATIC != 0
}

/**
 * Minimal class file reader (JVMS chapter 4): the constant pool, the class header and the method
 * table, everything else is skipped. No dependency, no class loading, so no user code runs at build.
 */
internal object ClassFiles {

    private val TYPE_IN_DESCRIPTOR = Regex("L([^;<>]+)[;<]")

    fun parse(bytes: ByteArray): ClassInfo {
        val input = DataInputStream(ByteArrayInputStream(bytes))
        require(input.readInt() == 0xCAFEBABE.toInt()) { "not a class file" }
        input.readUnsignedShort() // minor
        input.readUnsignedShort() // major

        val count = input.readUnsignedShort()
        val utf8 = arrayOfNulls<String>(count)
        val classNameIndexes = ArrayList<Int>()
        val classIndexToName = IntArray(count) { -1 }
        val descriptorIndexes = ArrayList<Int>()
        var index = 1
        while (index < count) {
            when (val tag = input.readUnsignedByte()) {
                1 -> utf8[index] = input.readUTF()
                3, 4 -> input.skipFully(4)
                5, 6 -> { input.skipFully(8); index++ }
                7 -> input.readUnsignedShort().let { classIndexToName[index] = it; classNameIndexes += it }
                8, 16 -> input.readUnsignedShort().let { if (tag == 16) descriptorIndexes += it }
                9, 10, 11, 17, 18 -> input.skipFully(4)
                12 -> { input.readUnsignedShort(); descriptorIndexes += input.readUnsignedShort() }
                15 -> input.skipFully(3)
                19, 20 -> input.skipFully(2)
                else -> throw IllegalArgumentException("unknown constant pool tag $tag")
            }
            index++
        }
        fun className(classIndex: Int) = utf8[classIndexToName[classIndex]]!!

        val access = input.readUnsignedShort()
        val name = className(input.readUnsignedShort())
        val superName = input.readUnsignedShort().let { if (it == 0) null else className(it) }
        val interfaces = List(input.readUnsignedShort()) { className(input.readUnsignedShort()) }

        val memberDescriptors = ArrayList<String>()
        repeat(input.readUnsignedShort()) { // fields
            input.readUnsignedShort()
            input.readUnsignedShort()
            memberDescriptors += utf8[input.readUnsignedShort()]!!
            input.skipAttributes()
        }
        val methods = List(input.readUnsignedShort()) {
            val method = MethodInfo(input.readUnsignedShort(), utf8[input.readUnsignedShort()]!!, utf8[input.readUnsignedShort()]!!)
            memberDescriptors += method.descriptor
            input.skipAttributes()
            method
        }

        val references = LinkedHashSet<String>()
        for (classNameIndex in classNameIndexes) {
            val value = utf8[classNameIndex]!!
            if (value.startsWith("[")) typesIn(value, references) else references += value
        }
        descriptorIndexes.mapNotNull { utf8[it] }.forEach { typesIn(it, references) }
        memberDescriptors.forEach { typesIn(it, references) }
        references -= name
        return ClassInfo(name, access, superName, interfaces, methods, references)
    }

    private fun typesIn(descriptor: String, into: MutableSet<String>) {
        TYPE_IN_DESCRIPTOR.findAll(descriptor).forEach { into += it.groupValues[1] }
    }

    private fun DataInputStream.skipAttributes() {
        repeat(readUnsignedShort()) {
            readUnsignedShort()
            skipFully(readInt())
        }
    }

    private fun DataInputStream.skipFully(bytes: Int) {
        var remaining = bytes
        while (remaining > 0) {
            val skipped = skipBytes(remaining)
            require(skipped > 0) { "truncated class file" }
            remaining -= skipped
        }
    }
}

/**
 * Class files reachable by internal name, from directories and jars, read lazily. Each entry knows
 * where it comes from, for error messages.
 */
internal class ClassPath(private val roots: List<Root>) : AutoCloseable {

    class Root(val file: File, val description: String)

    class Entry(val info: ClassInfo, val root: Root)

    private val zips = HashMap<File, ZipFile>()
    private val cache = HashMap<String, Entry?>()

    fun find(internalName: String): Entry? = cache.getOrPut(internalName) {
        val path = "$internalName.class"
        for (root in roots) {
            val bytes = if (root.file.isDirectory) {
                File(root.file, path).takeIf { it.isFile }?.readBytes()
            } else if (root.file.isFile) {
                val zip = zips.getOrPut(root.file) { ZipFile(root.file) }
                zip.getEntry(path)?.let { entry -> zip.getInputStream(entry).use { it.readBytes() } }
            } else {
                null
            }
            if (bytes != null) return@getOrPut Entry(ClassFiles.parse(bytes), root)
        }
        null
    }

    override fun close() {
        zips.values.forEach { it.close() }
    }
}
