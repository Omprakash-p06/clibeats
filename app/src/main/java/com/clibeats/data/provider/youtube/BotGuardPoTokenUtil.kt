@file:Suppress("MaxLineLength", "MagicNumber", "ReturnCount")

package com.clibeats.data.provider.youtube

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString

/** Transient BotGuard or PO-token minting error (safe to retry after cooldown). */
class PoTokenException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/** Indicates the device's Android WebView implementation cannot execute BotGuard JS. */
class BadWebViewException(message: String) : Exception(message)

internal fun buildExceptionForJsError(error: String): Exception =
    if (error.contains("SyntaxError")) {
        BadWebViewException(error)
    } else {
        PoTokenException(error)
    }

/**
 * Pure Kotlin helpers for YouTube's BotGuard `Create` / `GenerateIT` protocol and WebView
 * `Uint8Array` bridge serialization.
 */
internal object BotGuardPoTokenUtil {
    private const val DESCRAMBLE_OFFSET = 97

    fun parseChallengeData(rawChallengeData: String): String {
        val scrambled = Json.parseToJsonElement(rawChallengeData).jsonArray
        val challengeData =
            if (scrambled.size > 1 && scrambled[1].jsonPrimitive.isString) {
                val descrambled = descramble(scrambled[1].jsonPrimitive.content)
                Json.parseToJsonElement(descrambled).jsonArray
            } else {
                scrambled[0].jsonArray
            }

        val messageId = challengeData[0].jsonPrimitive.content
        val interpreterHash = challengeData[3].jsonPrimitive.content
        val program = challengeData[4].jsonPrimitive.content
        val globalName = challengeData[5].jsonPrimitive.content
        val clientExperimentsStateBlob = challengeData[7].jsonPrimitive.content

        val safeScript =
            challengeData[1]
                .takeIf { it !is JsonNull }
                ?.jsonArray
                ?.find { it.jsonPrimitive.isString }
        val trustedResourceUrl =
            challengeData[2]
                .takeIf { it !is JsonNull }
                ?.jsonArray
                ?.find { it.jsonPrimitive.isString }

        return Json.encodeToString(
            JsonObject.serializer(),
            JsonObject(
                mapOf(
                    "messageId" to JsonPrimitive(messageId),
                    "interpreterJavascript" to
                        JsonObject(
                            mapOf(
                                "privateDoNotAccessOrElseSafeScriptWrappedValue" to (safeScript ?: JsonNull),
                                "privateDoNotAccessOrElseTrustedResourceUrlWrappedValue" to
                                    (trustedResourceUrl ?: JsonNull),
                            ),
                        ),
                    "interpreterHash" to JsonPrimitive(interpreterHash),
                    "program" to JsonPrimitive(program),
                    "globalName" to JsonPrimitive(globalName),
                    "clientExperimentsStateBlob" to JsonPrimitive(clientExperimentsStateBlob),
                ),
            ),
        )
    }

    fun parseIntegrityTokenData(rawIntegrityTokenData: String): Pair<String, Long> {
        val integrityTokenData = Json.parseToJsonElement(rawIntegrityTokenData).jsonArray
        return base64ToU8(integrityTokenData[0].jsonPrimitive.content) to integrityTokenData[1].jsonPrimitive.long
    }

    fun stringToU8(identifier: String): String = newUint8Array(identifier.toByteArray(Charsets.UTF_8))

    fun u8ToBase64(poToken: String): String =
        poToken
            .split(",")
            .map { it.trim().toUByte().toByte() }
            .toByteArray()
            .toByteString()
            .base64()
            .replace("+", "-")
            .replace("/", "_")

    private fun descramble(scrambledChallenge: String): String =
        base64ToByteString(scrambledChallenge)
            .map { (it + DESCRAMBLE_OFFSET).toByte() }
            .toByteArray()
            .decodeToString()

    private fun base64ToU8(base64: String): String = newUint8Array(base64ToByteString(base64))

    private fun newUint8Array(contents: ByteArray): String =
        "new Uint8Array([" + contents.joinToString(separator = ",") { it.toUByte().toString() } + "])"

    private fun base64ToByteString(base64: String): ByteArray {
        val normalized =
            base64
                .replace('-', '+')
                .replace('_', '/')
                .replace('.', '=')
        return (normalized.decodeBase64() ?: throw PoTokenException("Cannot base64 decode BotGuard payload"))
            .toByteArray()
    }

    /** Offline HTML page loaded into a network-blocked WebView to run the BotGuard VM locally. */
    const val PO_TOKEN_HTML = """<!DOCTYPE html>
<html lang="en"><head><title></title><script>
    var bgVmFunctions = null;
    var bgVm = null;
    var bgProgram = null;
    var poTokenMinter = null;

    function loadBotGuard(challengeData) {
      bgVm = window[challengeData.globalName];
      bgProgram = challengeData.program;
      bgVmFunctions = null;
      if (!bgVm) throw new Error('[BotGuardClient]: VM not found');
      if (!bgVm.a) throw new Error('[BotGuardClient]: Could not load program');
      var vmFunctionsCallback = function (asyncSnapshotFunction, shutdownFunction, passEventFunction, checkCameraFunction) {
        bgVmFunctions = {
          asyncSnapshotFunction: asyncSnapshotFunction,
          shutdownFunction: shutdownFunction,
          passEventFunction: passEventFunction,
          checkCameraFunction: checkCameraFunction
        };
      };
      try {
        bgVm.a(bgProgram, vmFunctionsCallback, true, undefined, function () {}, [ [], [] ]);
      } catch (e) {
        throw new Error('[BotGuardClient]: Failed to execute program: ' + e.message);
      }
      return new Promise(function (resolve, reject) {
        var attempts = 0;
        var maxAttempts = 8000;
        var checkInterval = setInterval(function () {
          if (bgVmFunctions && bgVmFunctions.asyncSnapshotFunction) {
            clearInterval(checkInterval);
            resolve({ vmFunctions: bgVmFunctions, vm: bgVm, program: bgProgram });
          } else if (attempts >= maxAttempts) {
            clearInterval(checkInterval);
            reject(new Error('[BotGuardClient]: Timeout waiting for asyncSnapshotFunction'));
          }
          attempts++;
        }, 1);
      });
    }

    function snapshot(botguard, args) {
      return new Promise(function (resolve, reject) {
        if (!botguard.vmFunctions || !botguard.vmFunctions.asyncSnapshotFunction) {
          return reject(new Error('[BotGuardClient]: Async snapshot function not found'));
        }
        try {
          botguard.vmFunctions.asyncSnapshotFunction(
            function (response) { resolve(response); },
            [args.contentBinding, args.signedTimestamp, args.webPoSignalOutput, args.skipPrivacyBuffer]
          );
        } catch (e) {
          reject(new Error('[BotGuardClient]: Snapshot failed: ' + e.message));
        }
      });
    }

    function runBotGuard(challengeData) {
      var interpreterJs = challengeData.interpreterJavascript.privateDoNotAccessOrElseSafeScriptWrappedValue;
      if (interpreterJs) {
        new Function(interpreterJs)();
      } else {
        throw new Error('[BotGuardClient]: No interpreter JavaScript');
      }
      var webPoSignalOutput = [];
      return loadBotGuard({
        globalName: challengeData.globalName,
        program: challengeData.program
      }).then(function (botguard) {
        return snapshot(botguard, { webPoSignalOutput: webPoSignalOutput });
      }).then(function (botguardResponse) {
        return { webPoSignalOutput: webPoSignalOutput, botguardResponse: botguardResponse };
      });
    }

    async function createPoTokenMinter(webPoSignalOutput, integrityToken) {
      var getMinter = webPoSignalOutput[0];
      if (!getMinter || typeof getMinter !== 'function') {
        throw new Error('PMD:Invalid - webPoSignalOutput[0] is not a function');
      }
      var minterResult = getMinter(integrityToken);
      var mintCallback = (minterResult && typeof minterResult.then === 'function')
        ? await minterResult
        : minterResult;
      if (!mintCallback || typeof mintCallback !== 'function') {
        throw new Error('APF:Invalid - mintCallback is not a function');
      }
      poTokenMinter = mintCallback;
    }

    async function obtainPoToken(identifier) {
      if (!poTokenMinter) {
        throw new Error('MNT:NotInit - poTokenMinter not initialized');
      }
      var mintResult = poTokenMinter(identifier);
      var result = (mintResult && typeof mintResult.then === 'function')
        ? await mintResult
        : mintResult;
      if (!result || !(result instanceof Uint8Array)) {
        throw new Error('ODM:Invalid - result is not Uint8Array');
      }
      return result;
    }
</script></head><body></body></html>"""
}
