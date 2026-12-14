package org.mindcraftce.mindcraftUnleashed.core.llm

import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage

// places cache breakpoints before the trailing state message
internal object PromptCache {
    fun lastStableIndex(messages: List<ChatMessage>, markable: (ChatMessage) -> Boolean): Int {
        for (i in messages.size - 2 downTo maxOf(0, messages.size - 4)) {
            val m = messages[i]
            if (m.role == "system") return -1
            if (markable(m)) return i
        }
        return -1
    }

    fun openRouterBreakpoints(messages: List<ChatMessage>): Set<Int> = buildSet {
        val firstSystem = messages.indexOfFirst { it.role == "system" && !it.content.isNullOrEmpty() }
        if (firstSystem >= 0) add(firstSystem)
        val last = lastStableIndex(messages) { !it.content.isNullOrEmpty() || !it.images.isNullOrEmpty() }
        if (last >= 0) add(last)
    }
}
