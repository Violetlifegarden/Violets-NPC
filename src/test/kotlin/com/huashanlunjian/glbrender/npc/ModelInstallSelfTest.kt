package com.huashanlunjian.glbrender.npc

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime

/** Exercise the common startup path from the built JAR, never the developer's run directory. */
fun main(args: Array<String>) {
    val source = Path.of(args.single())
    for (name in listOf("cesium.glb", "cesium.json", "license.txt")) {
        val url = GlbModels::class.java.getResource("/assets/glbrender/defaults/$name")
        check(url?.protocol == "jar") { "Missing packaged resource: $name ($url)" }
    }
    val root = Files.createTempDirectory("glbrender-install-test-")
    try {
        fun start(instance: Path, vararg expected: String) {
            GlbModels.load(instance, instance.resolve("config"))
            check(GlbModels.ids() == expected.toList()) { "${instance.fileName}: ${GlbModels.ids()} != ${expected.toList()}" }
            check(GlbModels.registry.ids() == GlbModels.ids())
            check(GlbModels.defaultId == expected.first())
            check(GlbModels.renderId("") { false } == expected.first())
        }

        val fresh = root.resolve("fresh")
        val models = fresh.resolve("models")
        val configs = fresh.resolve("config/glbrender/models")
        val demo = models.resolve("cesium.glb")
        val example = configs.resolve("cesium.json")
        start(fresh, "cesium")
        check(Files.mismatch(demo, source) == -1L && Files.isRegularFile(example))
        check(GlbModels.descriptor("cesium") == GlbModelDescriptor("cesium", demo))
        val old = FileTime.fromMillis(1_600_000_000_000L)
        Files.setLastModifiedTime(demo, old)
        Files.setLastModifiedTime(example, old)
        start(fresh, "cesium")
        check(Files.getLastModifiedTime(demo) == old && Files.getLastModifiedTime(example) == old)

        // User descriptors win by ID and by normalized path. Only loose top-level GLBs auto-register.
        for (name in listOf("zeta.glb", "a.GLB", "configured.glb", "hero.glb")) Files.copy(source, models.resolve(name))
        Files.copy(source, Files.createDirectory(models.resolve("pack")).resolve("nested.glb"))
        Files.writeString(models.resolve("truncated.glb"), "glTF")
        Files.writeString(configs.resolve("00-broken.json"), "{")
        Files.writeString(configs.resolve("01-missing.json"), """{"id":"lost","model":"missing.glb"}""")
        Files.writeString(configs.resolve("02-invalid.json"),
            """{"id":"invalid","model":"models/cesium.glb","scale":"NaN"}""")
        Files.writeString(configs.resolve("hero.json"),
            """{"id":"hero","model":"models/./configured.glb","scale":2,"yaw_offset":45,"merge_shared_clips":true}""")
        start(fresh, "hero", "cesium", "a", "zeta")
        val hero = checkNotNull(GlbModels.descriptor("hero"))
        check(hero.scale == 2f && hero.yawOffset == 45f && hero.mergeSharedClips)
        check(GlbModels.renderId("hero") { it == "hero" } == "cesium")
        check(GlbModels.renderId("missing") { false } == "cesium")
        check(GlbModels.renderId("a") { false } == "a")

        // An edited descriptor is no longer the stock example, even under its original filename.
        val custom = """{"id":"custom","model":"models/cesium.glb","ground_offset_y":0.25}"""
        Files.writeString(example, custom)
        start(fresh, "custom", "hero", "a", "zeta")
        check(Files.readString(example) == custom && GlbModels.descriptor("custom")?.groundOffsetY == 0.25f)

        val upgrade = root.resolve("upgrade")
        val legacyDir = Files.createDirectories(upgrade.resolve("models"))
        Files.copy(source, legacyDir.resolve("luka.glb"))
        Files.copy(source, upgrade.resolve("cesium.glb"))
        start(upgrade, "luka", "cesium")
        check(GlbModels.descriptor("cesium")?.modelPath == upgrade.resolve("cesium.glb"))

        System.setProperty("glbrender.npcModel", "invalid\u0000path")
        try {
            start(root.resolve("invalid-override"), "cesium")
        } finally {
            System.clearProperty("glbrender.npcModel")
        }

        val damaged = root.resolve("damaged")
        val userFile = Files.createDirectories(damaged.resolve("models")).resolve("cesium.glb")
        Files.writeString(userFile, "do not replace")
        val userConfig = Files.createDirectories(damaged.resolve("config/glbrender/models")).resolve("cesium.json")
        Files.writeString(userConfig, "malformed")
        start(damaged, "cesium")
        check(Files.readString(userFile) == "do not replace" && Files.readString(userConfig) == "malformed")
        check(Files.mismatch(GlbModels.descriptor("cesium")!!.modelPath, source) == -1L)

        // The configured ID is taken but its model isn't the bundled file. Keep both accessible.
        Files.copy(source, damaged.resolve("other.glb"))
        Files.writeString(userConfig, """{"id":"cesium","model":"other.glb"}""")
        start(damaged, "cesium", "cesium_demo1")
        check(GlbModels.descriptor("cesium")!!.modelPath == damaged.resolve("other.glb"))
        check(GlbModels.renderId("cesium") { it == "cesium" } == "cesium_demo1")

        val blocked = Files.createDirectory(root.resolve("blocked"))
        Files.writeString(blocked.resolve("models"), "not a directory")
        Files.writeString(blocked.resolve("config"), "not a directory")
        start(blocked, "cesium")
        check(Files.mismatch(GlbModels.descriptor("cesium")!!.modelPath, source) == -1L)
        println("Model installation checks passed: packaged demo, restart, discovery, precedence, upgrade, fallback.")
    } finally {
        root.toFile().deleteRecursively()
    }
}
