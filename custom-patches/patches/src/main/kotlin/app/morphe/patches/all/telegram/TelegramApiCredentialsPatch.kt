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
import app.morphe.patcher.patch.classDefForEach
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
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

        // 2) the id. R8 shrank it to a *byte* field (const 4 -> sput-byte), which cannot hold a bigger id, so the
        //    field is left alone and every read of it (sget-byte) is replaced with a plain "const <your id>".
        val storeIndex = instructions.withIndex().firstOrNull { (i, ins) ->
            (ins.opcode == Opcode.CONST_4 || ins.opcode == Opcode.CONST_16) &&
                (ins as NarrowLiteralInstruction).narrowLiteral == OFFICIAL_API_ID &&
                instructions.drop(i + 1).take(3).any { next ->
                    next.opcode == Opcode.SPUT_BYTE &&
                        (next as OneRegisterInstruction).registerA == (ins as OneRegisterInstruction).registerA
                }
        }?.index
        check(storeIndex != null) { "The official api_id (4) store was not found in ${method.definingClass}." }
        val storeReg = (instructions[storeIndex] as OneRegisterInstruction).registerA
        val fieldRef = instructions.drop(storeIndex + 1).take(3).first {
            it.opcode == Opcode.SPUT_BYTE && (it as OneRegisterInstruction).registerA == storeReg
        }.let { (it as ReferenceInstruction).reference as FieldReference }
        val fieldText = fieldRef.toString()

        // find the readers in every class (read-only pass first, edit afterwards)
        data class Reader(val classType: String, val name: String, val params: List<String>, val ret: String)
        val readers = mutableListOf<Reader>()
        classDefForEach { classDef ->
            classDef.methods.forEach { m ->
                val hit = m.implementation?.instructions?.any { ins ->
                    ins.opcode == Opcode.SGET_BYTE && (ins as ReferenceInstruction).reference.toString() == fieldText
                } == true
                if (hit) readers.add(Reader(classDef.type, m.name, m.parameterTypes.map { it.toString() }, m.returnType))
            }
        }
        check(readers.isNotEmpty()) { "Nothing reads the api_id field $fieldText." }

        var replaced = 0
        readers.forEach { r ->
            val mutableMethod = mutableClassDefBy(r.classType).methods.first {
                it.name == r.name && it.returnType == r.ret && it.parameterTypes.map { p -> p.toString() } == r.params
            }
            val list = mutableMethod.implementation!!.instructions.toList()
            list.forEachIndexed { index, ins ->
                if (ins.opcode == Opcode.SGET_BYTE && (ins as ReferenceInstruction).reference.toString() == fieldText) {
                    val reg = (ins as OneRegisterInstruction).registerA
                    mutableMethod.replaceInstruction(index, "const v$reg, $apiId")
                    replaced++
                }
            }
        }
        println("Telegram own API credentials: hash replaced in ${method.definingClass}; id replaced at $replaced read(s) in ${readers.size} method(s).")
    }
}
