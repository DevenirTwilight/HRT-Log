package net.plainnotes.app.data

import android.content.Context
import android.content.ContextWrapper
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants.*
import java.io.File
import java.util.UUID

internal enum class GenerationDirectoryRejection {
    PARENT_TYPE, PARENT_OWNER, PARENT_MODE,
    GENERATION_TYPE, GENERATION_OWNER, GENERATION_MODE,
    RECORDED_DEVICE, RECORDED_INODE, RECORDED_BOTH,
    HELD_DEVICE, HELD_INODE, HELD_BOTH
}

internal class GenerationDirectoryRejected(val reason:GenerationDirectoryRejection):
    IllegalStateException("Generation directory identity check failed")

/** Kernel-held private generation directory. SQLite, key.wrap and inner ciphertext stay anchored
 * to this FD for the lifetime of every SQLCipher connection. No rename or deletion is performed. */
internal class LibraryGenerationContext private constructor(base:Context,val generation:UUID,
    private val physical:File,private val held:ParcelFileDescriptor):ContextWrapper(base),AutoCloseable {
    private val stat=Os.fstat(held.fileDescriptor)
    private val anchor=File("/proc/self/fd/${held.fd}")
    val databaseAlias="notes.gen.db.$generation"
    val device get()=stat.st_dev
    val inode get()=stat.st_ino
    override fun getApplicationContext():Context=this
    override fun getDatabasePath(name:String):File {require(name=="notes.db");checkCurrent();return File(anchor,name)}
    override fun getNoBackupFilesDir():File {
        checkCurrent()
        // Existing owned-file code opens this parent with O_NOFOLLOW. A bare proc FD is a
        // symlink; trailing "." selects the SAME held directory inode without following a leaf.
        return File(anchor,".")
    }
    fun checkCurrent() {
        val current=Os.lstat(physical.path)
        requirePrivate(current,parent=false)
        requireIdentity(current.st_dev==stat.st_dev,current.st_ino==stat.st_ino,recorded=false)
    }
    fun sync() {checkCurrent();Os.fsync(held.fileDescriptor)}
    override fun close()=held.close()
    companion object {
        private fun requirePrivate(s:android.system.StructStat, parent:Boolean) {
            val reason=when {
                !S_ISDIR(s.st_mode)->if(parent)GenerationDirectoryRejection.PARENT_TYPE else GenerationDirectoryRejection.GENERATION_TYPE
                s.st_uid!=Os.getuid()->if(parent)GenerationDirectoryRejection.PARENT_OWNER else GenerationDirectoryRejection.GENERATION_OWNER
                s.st_mode and 63!=0->if(parent)GenerationDirectoryRejection.PARENT_MODE else GenerationDirectoryRejection.GENERATION_MODE
                else->return
            }
            throw GenerationDirectoryRejected(reason)
        }

        internal fun requireIdentity(deviceMatches:Boolean, inodeMatches:Boolean, recorded:Boolean) {
            val reason=when {
                deviceMatches && inodeMatches->return
                !deviceMatches && !inodeMatches->if(recorded)GenerationDirectoryRejection.RECORDED_BOTH else GenerationDirectoryRejection.HELD_BOTH
                !deviceMatches->if(recorded)GenerationDirectoryRejection.RECORDED_DEVICE else GenerationDirectoryRejection.HELD_DEVICE
                else->if(recorded)GenerationDirectoryRejection.RECORDED_INODE else GenerationDirectoryRejection.HELD_INODE
            }
            throw GenerationDirectoryRejected(reason)
        }
        fun directory(base:Context)=File(base.noBackupFilesDir,"library-generations-v1")
        fun open(base:Context,id:UUID,create:Boolean,expected:Pair<Long,Long>?=null):LibraryGenerationContext {
            val root=directory(base)
            if(create && !root.exists()) {Os.mkdir(root.path,448);val parent=Os.open(base.noBackupFilesDir.path,O_RDONLY or O_NONBLOCK or O_NOFOLLOW or O_CLOEXEC,0);try {Os.fsync(parent)}finally {Os.close(parent)}}
            val parent=Os.open(root.path,O_RDONLY or O_NONBLOCK or O_NOFOLLOW or O_CLOEXEC,0)
            try {
                requirePrivate(Os.fstat(parent),parent=true)
                val physical=File(root,id.toString())
                // Do not borrow a closed descriptor. The parent FD itself remains held here.
                val parentOwned=ParcelFileDescriptor.dup(parent)
                val fd=try {
                    val path="/proc/self/fd/${parentOwned.fd}/$id"
                    if(create) {Os.mkdir(path,448);Os.fsync(parent)}
                    Os.open(path,O_RDONLY or O_NONBLOCK or O_NOFOLLOW or O_CLOEXEC,0)
                }finally {parentOwned.close()}
                try {
                    val s=Os.fstat(fd);requirePrivate(s,parent=false)
                    if(expected!=null)requireIdentity(s.st_dev==expected.first,s.st_ino==expected.second,recorded=true)
                    val owned=ParcelFileDescriptor.dup(fd)
                    try {return LibraryGenerationContext(base.applicationContext,id,physical,owned).also {it.checkCurrent()}}
                    catch(e:Throwable) {owned.close();throw e}
                } finally {Os.close(fd)}
            } finally {Os.close(parent)}
        }
    }
}
