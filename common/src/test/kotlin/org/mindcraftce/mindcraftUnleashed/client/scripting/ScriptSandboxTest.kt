package org.mindcraftce.mindcraftUnleashed.client.scripting

import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ScriptSandboxTest {

    @Test
    fun testAllowsBenignIdentifiersContainingBannedSubstrings() {
        assertNull(ScriptSandbox.rejectionReason("let process_count = 3; log(process_count);"))
        assertNull(ScriptSandbox.rejectionReason("const evaluation = computeValue(); bot.chat(evaluation);"))
        assertNull(ScriptSandbox.rejectionReason("function myFunction() { return 1; } myFunction();"))
        assertNull(ScriptSandbox.rejectionReason("let important = true; if (important) log('ok');"))
    }

    @Test
    fun testRejectsDynamicCodeEvaluation() {
        assertNotNull(ScriptSandbox.rejectionReason("eval('1+1')"))
        assertNotNull(ScriptSandbox.rejectionReason("new Function('return 1')()"))
        assertNotNull(ScriptSandbox.rejectionReason("import('node:fs')"))
        assertNotNull(ScriptSandbox.rejectionReason("require('fs')"))
        assertNotNull(ScriptSandbox.rejectionReason("import fs from 'fs'"))
    }

    @Test
    fun rejectsEvalWithWhitespaceBeforeParentheses() {
        assertNotNull(ScriptSandbox.rejectionReason("eval ('x')"))
    }
}
