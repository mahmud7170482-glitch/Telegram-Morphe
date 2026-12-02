/*
 * Telegram own API credentials.
 *
 * Telegram ships with its own api_id / api_hash. A re-signed Telegram is refused with those (phone login
 * just loops back to the first screen). This patch swaps them for the owner's own values from
 * https://my.telegram.org -> API development tools.
 *
 * The values are read from the environment variables TG_API_ID and TG_API_HASH while patching, so they
 * never live in the source. The class holding them is scrambled and renamed in every Telegram release, so it
 * is found by the hash string it contains, not by its name.
 */

package app.morphe.patches.all.telegram

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.patch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.StringReference

private const val OFFICIAL_API_HASH = "014b35b6184100b085b0d0572f9b5103"
private const val OFFICIAL_API_ID = 4

private object OfficialCredentialsFingerprint : Fingerprint(
    strings = listOf(OFFICIAL_API_HASH)
)

@Suppress("unused")
val telegramApiCredentialsPatch = patch(
    name = "Telegram own API credentials",
    description = "Replaces Telegram's built-in api_id and api_hash with yours (environment variables " +
        "TG_API_ID and TG_API_HASH). Needed for login to work on a re-signed Telegram.",
    default = false
) {
    execute {
        val apiId = System.getenv("TG_API_ID")?.trim().orEmpty()
        val apiHash = System.getenv("TG_API_HASH")?.trim().orEmpty()
        check(Regex("[0-9]{1,9}").matches(apiId)) {
            "TG_API_ID is missing or not a number. Add it as a repository secret."
        }
        check(Regex("[0-9a-fA-F]{32}").matches(apiHash)) {
            "TG_API_HASH is missing or not 32 hex characters. Add it as a repository secret."
        }

        val method = OfficialCredentialsFingerprint.method
        val instructions = method.implementation!!.instructions.toList()

        // 1) the hash string
        val hashIndex = instructions.indexOfFirst {
            (it.opcode == Opcode.CONST_STRING || it.opcode == Opcode.CONST_STRING_JUMBO) &&
                ((it as ReferenceInstruction).reference as StringReference).string == OFFICIAL_API_HASH
        }
        check(hashIndex >= 0) { "The official api_hash was not found in ${method.definingClass}" }
        val hashRegister = (instructions[hashIndex] as OneRegisterInstruction).registerA
        method.replaceInstruction(hashIndex, "const-string v$hashRegister, \"${apiHash.lowercase()}\"")

        // 2) the id: a "const 4" that is stored into a static int field soon after (any distance up to 8)
        val idIndex = instructions.withIndex().firstOrNull { (i, ins) ->
            (ins.opcode == Opcode.CONST_4 || ins.opcode == Opcode.CONST_16 || ins.opcode == Opcode.CONST) &&
                (ins as NarrowLiteralInstruction).narrowLiteral == OFFICIAL_API_ID &&
                instructions.drop(i + 1).take(8).any { next ->
                    next.opcode == Opcode.SPUT &&
                        (next as OneRegisterInstruction).registerA == (ins as OneRegisterInstruction).registerA
                }
        }?.index
        if (idIndex == null) {
            println("---- DUMP of ${method.definingClass}.${method.name} (api_id not found) ----")
            instructions.forEachIndexed { i, ins ->
                val reg = (ins as? OneRegisterInstruction)?.let { " v${it.registerA}" } ?: ""
                val lit = (ins as? NarrowLiteralInstruction)?.let { " lit=${it.narrowLiteral}" } ?: ""
                val ref = (ins as? ReferenceInstruction)?.reference?.let { r ->
                    " ref=" + (if (r is StringReference) "\"${r.string.take(6)}...\"" else r.toString())
                } ?: ""
                println("  $i ${ins.opcode}$reg$lit$ref")
            }
            println("---- END DUMP ----")
        }
        check(idIndex != null) {
            "The official api_id (4) was not found in ${method.definingClass}. See the DUMP above in the log."
        }
        val idRegister = (instructions[idIndex] as OneRegisterInstruction).registerA
        method.replaceInstruction(idIndex, "const v$idRegister, $apiId")
        println("Telegram own API credentials: replaced in ${method.definingClass} (id and hash).")
    }
}
