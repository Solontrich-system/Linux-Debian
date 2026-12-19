package dev.sandbox.linux

object LinuxBridge {
    init {
        System.loadLibrary("linux_sandbox")
    }

    external fun init(): String
    external fun importRootfs(archive: String, destination: String): String
    external fun checkRootfs(rootfs: String): String
    external fun start(proot: String, rootfs: String, executable: String): String
    external fun testUname(proot: String, rootfs: String): String
    external fun stop(): String
}
