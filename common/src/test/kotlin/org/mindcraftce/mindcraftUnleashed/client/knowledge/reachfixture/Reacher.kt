package org.mindcraftce.mindcraftUnleashed.client.knowledge.reachfixture

import java.io.File

// fixture for MemberCheckTest
class Reacher {
    fun energy(): Int = 42 + helperSafe()
    fun readsFile(): Boolean = File("/tmp/x").exists()
    fun indirect(): Boolean = level1()
    fun viaLambda(): Boolean = listOf(1).any { File("/tmp/$it").exists() }
    fun tooDeep(): Boolean = d1()

    private fun helperSafe() = 1
    private fun level1() = level2()
    private fun level2() = File("/tmp/y").isFile
    private fun d1() = d2()
    private fun d2() = d3()
    private fun d3() = d4()
    private fun d4() = File("/tmp/z").exists()
}
