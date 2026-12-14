package org.mindcraftce.mindcraftUnleashed.client.scripting

import org.mindcraftce.mindcraftUnleashed.client.knowledge.Library
import org.mindcraftce.mindcraftUnleashed.core.packs.PackApproval
import org.mindcraftce.mindcraftUnleashed.core.packs.PackTrust

// shared bot layer trust approvals in <library>/pack-trust.json
fun PackTrust.readAuto(): Map<String, PackApproval> = read(Library.root)

fun PackTrust.writeAuto(approvals: Map<String, PackApproval>) = write(Library.root, approvals)
