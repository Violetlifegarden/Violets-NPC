package com.huashanlunjian.glbrender.tools

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.system.exitProcess
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

fun main(args: Array<String>) {
    exitProcess(runSceneCommand(args))
}

internal fun runSceneCommand(args: Array<String>): Int {
    var repository: Path? = null
    var built = false
    return try {
        require(args.size in 6..7 && args[0] in setOf("check", "deploy")) {
            "Usage: SceneCheckKt <check|deploy> <root> <show> <part-or-empty> <true|false> <named|nearby> [target]"
        }
        val command = args[0]
        require(args.size == if (command == "deploy") 7 else 6) { "$command received the wrong number of arguments" }
        require(command != "deploy" || args[6].isNotBlank()) { "An explicit scene target directory is required" }
        val root = Paths.get(args[1]).toAbsolutePath().normalize()
        repository = root
        val part = args[3].takeUnless { it.isBlank() || it == "-" }
        val rehearsal = args[4].toBooleanStrictOrNull() ?: error("rehearsal must be true or false")
        val bundle = SceneArtifacts.build(root, args[2], part, rehearsal, args[5])
        built = true
        if (command == "check") {
            SceneHarness.check(bundle)
        } else {
            val proof = bundle.path.toAbsolutePath().parent.resolve("check.json")
            val deployed = SceneArtifacts.deploy(bundle, Paths.get(args[6]), proof)
            require(sceneSha256(Files.readAllBytes(deployed)) == bundle.sha256) { "Deployed copy SHA-256 mismatch: $deployed" }
            println("sceneDeploy PASS ${bundle.show}/${bundle.parts.joinToString(",")}: sha256=${bundle.sha256.take(12)}; target=$deployed")
        }
        0
    } catch (failure: Throwable) {
        if (!built && repository != null) {
            try {
                val proof = repository.resolve("build/scenes/check.json")
                Files.createDirectories(proof.parent)
                val report = buildJsonObject {
                    put("passed", false)
                    put("sha256", "")
                    put("show", args.getOrNull(2).orEmpty())
                    put("parts", sceneJson(args.getOrNull(3)?.split(',') ?: emptyList<String>()))
                    put("metrics", buildJsonObject { put("ticks", 0); put("calls", 0) })
                    put("errors", sceneJson(listOf("part=build tick=0: ${failure.message ?: failure.javaClass.simpleName}")))
                }
                Files.writeString(proof, report.toString())
                System.err.println("scene build failure proof=$proof")
            } catch (reportFailure: Exception) {
                failure.addSuppressed(reportFailure)
                System.err.println("Could not write scene failure proof: ${reportFailure.message}")
            }
        }
        System.err.println("scene${args.firstOrNull()?.replaceFirstChar { it.uppercase() } ?: "Check"} FAIL: ${failure.message ?: failure.javaClass.simpleName}")
        1
    }
}
