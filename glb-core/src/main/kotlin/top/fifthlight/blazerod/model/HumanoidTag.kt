package top.fifthlight.blazerod.model

// VRM spec: https://github.com/vrm-c/vrm-specification/blob/master/specification/VRMC_vrm-1.0/humanoid.md#list-of-humanoid-bones
// PMX reference: https://vrstormlab.com/dancexr/features/bones
enum class HumanoidTag(
    val vrmName: String? = null,
    val pmxEnglish: String? = null,
    val pmxJapanese: String? = null,
) {
    // Torso
    HIPS(vrmName = "hips", pmxEnglish = "Center", pmxJapanese = "センター"),
    SPINE(vrmName = "spine", pmxEnglish = "Torso", pmxJapanese = "上半身"),
    CHEST(vrmName = "chest", pmxEnglish = "Torso2", pmxJapanese = "上半身2"),
    UPPER_CHEST(vrmName = "upperChest"),
    NECK(vrmName = "neck", pmxEnglish = "Neck", pmxJapanese = "首"),

    // Head
    HEAD(vrmName = "head", pmxEnglish = "Head", pmxJapanese = "頭"),

    // Disable them because we have no correct VRM gaze control
    // LEFT_EYE(vrmName = "leftEye", pmxEnglish = "LeftEye", pmxJapanese = "左目"),
    // RIGHT_EYE(vrmName = "rightEye", pmxEnglish = "RightEye", pmxJapanese = "右目"),
    JAW(vrmName = "jaw"),

    // Leg
    LEFT_UPPER_LEG(vrmName = "leftUpperLeg", pmxEnglish = "LeftLeg", pmxJapanese = "左足"),
    LEFT_LOWER_LEG(vrmName = "leftLowerLeg", pmxEnglish = "LeftKnee", pmxJapanese = "左ひざ"),
    LEFT_FOOT(vrmName = "leftFoot", pmxEnglish = "LeftAnkle", pmxJapanese = "左足首"),
    LEFT_TOES(vrmName = "leftToes", pmxEnglish = "LeftToe", pmxJapanese = "左つま先"),
    LEFT_LEG_IK(pmxEnglish = "Left Leg IK", pmxJapanese = "左足ＩＫ"),
    LEFT_TOE_IK(pmxEnglish = "Left Toe IK", pmxJapanese = "左つま先ＩＫ"),
    
    RIGHT_UPPER_LEG(vrmName = "rightUpperLeg", pmxEnglish = "RightLeg", pmxJapanese = "右足"),
    RIGHT_LOWER_LEG(vrmName = "rightLowerLeg", pmxEnglish = "RightKnee", pmxJapanese = "右ひざ"),
    RIGHT_FOOT(vrmName = "rightFoot", pmxEnglish = "RightAnkle", pmxJapanese = "右足首"),
    RIGHT_TOES(vrmName = "rightToes", pmxEnglish = "RightToe", pmxJapanese = "右つま先"),
    RIGHT_LEG_IK(pmxEnglish = "Right Leg IK", pmxJapanese = "右足ＩＫ"),
    RIGHT_TOE_IK(pmxEnglish = "Right Toe IK", pmxJapanese = "右つま先ＩＫ"),

    // Arm
    LEFT_SHOULDER(vrmName = "leftShoulder", pmxEnglish = "LeftShoulder", pmxJapanese = "左肩"),
    LEFT_UPPER_ARM(vrmName = "leftUpperArm", pmxEnglish = "LeftArm", pmxJapanese = "左腕"),
    LEFT_LOWER_ARM(vrmName = "leftLowerArm", pmxEnglish = "LeftElbow", pmxJapanese = "左ひじ"),
    LEFT_HAND(vrmName = "leftHand", pmxEnglish = "LeftWrist", pmxJapanese = "左手首"),
    RIGHT_SHOULDER(vrmName = "rightShoulder", pmxEnglish = "RightShoulder", pmxJapanese = "右肩"),
    RIGHT_UPPER_ARM(vrmName = "rightUpperArm", pmxEnglish = "RightArm", pmxJapanese = "右腕"),
    RIGHT_LOWER_ARM(vrmName = "rightLowerArm", pmxEnglish = "RightElbow", pmxJapanese = "右ひじ"),
    RIGHT_HAND(vrmName = "rightHand", pmxEnglish = "RightWrist", pmxJapanese = "右手首"),

    // Finger
    LEFT_THUMB_METACARPAL(vrmName = "leftThumbMetacarpal", pmxEnglish = "LeftThumb1", pmxJapanese = "左親指１"),
    LEFT_THUMB_PROXIMAL(vrmName = "leftThumbProximal", pmxEnglish = "LeftThumb2", pmxJapanese = "左親指２"),
    LEFT_THUMB_DISTAL(vrmName = "leftThumbDistal", pmxEnglish = "LeftThumb3", pmxJapanese = "左親指３"),
    LEFT_INDEX_PROXIMAL(vrmName = "leftIndexProximal", pmxEnglish = "LeftIndexFinger1", pmxJapanese = "左人指１"),
    LEFT_INDEX_INTERMEDIATE(
        vrmName = "leftIndexIntermediate",
        pmxEnglish = "LeftIndexFinger2",
        pmxJapanese = "左人指２"
    ),
    LEFT_INDEX_DISTAL(vrmName = "leftIndexDistal", pmxEnglish = "LeftIndexFinger3", pmxJapanese = "左人指３"),
    LEFT_MIDDLE_PROXIMAL(vrmName = "leftMiddleProximal", pmxEnglish = "LeftMiddleFinger1", pmxJapanese = "左中指１"),
    LEFT_MIDDLE_INTERMEDIATE(
        vrmName = "leftMiddleIntermediate",
        pmxEnglish = "LeftMiddleFinger2",
        pmxJapanese = "左中指２"
    ),
    LEFT_MIDDLE_DISTAL(vrmName = "leftMiddleDistal", pmxEnglish = "LeftMiddleFinger3", pmxJapanese = "左中指３"),
    LEFT_RING_PROXIMAL(vrmName = "leftRingProximal", pmxEnglish = "LeftRingFinger1", pmxJapanese = "左薬指１"),
    LEFT_RING_INTERMEDIATE(vrmName = "leftRingIntermediate", pmxEnglish = "LeftRingFinger2", pmxJapanese = "左薬指２"),
    LEFT_RING_DISTAL(vrmName = "leftRingDistal", pmxEnglish = "LeftRingFinger3", pmxJapanese = "左薬指３"),
    LEFT_LITTLE_PROXIMAL(vrmName = "leftLittleProximal", pmxEnglish = "LeftPinky1", pmxJapanese = "左小指１"),
    LEFT_LITTLE_INTERMEDIATE(vrmName = "leftLittleIntermediate", pmxEnglish = "LeftPinky2", pmxJapanese = "左小指２"),
    LEFT_LITTLE_DISTAL(vrmName = "leftLittleDistal", pmxEnglish = "LeftPinky3", pmxJapanese = "左小指３"),
    RIGHT_THUMB_METACARPAL(vrmName = "rightThumbMetacarpal", pmxEnglish = "RightThumb1", pmxJapanese = "右親指１"),
    RIGHT_THUMB_PROXIMAL(vrmName = "rightThumbProximal", pmxEnglish = "RightThumb2", pmxJapanese = "右親指２"),
    RIGHT_THUMB_DISTAL(vrmName = "rightThumbDistal", pmxEnglish = "RightThumb3", pmxJapanese = "右親指３"),
    RIGHT_INDEX_PROXIMAL(vrmName = "rightIndexProximal", pmxEnglish = "RightIndexFinger1", pmxJapanese = "右人指１"),
    RIGHT_INDEX_INTERMEDIATE(
        vrmName = "rightIndexIntermediate",
        pmxEnglish = "RightIndexFinger2",
        pmxJapanese = "右人指２"
    ),
    RIGHT_INDEX_DISTAL(vrmName = "rightIndexDistal", pmxEnglish = "RightIndexFinger3", pmxJapanese = "右人指３"),
    RIGHT_MIDDLE_PROXIMAL(vrmName = "rightMiddleProximal", pmxEnglish = "RightMiddleFinger1", pmxJapanese = "右中指１"),
    RIGHT_MIDDLE_INTERMEDIATE(
        vrmName = "rightMiddleIntermediate",
        pmxEnglish = "RightMiddleFinger2",
        pmxJapanese = "右中指２"
    ),
    RIGHT_MIDDLE_DISTAL(vrmName = "rightMiddleDistal", pmxEnglish = "RightMiddleFinger3", pmxJapanese = "右中指３"),
    RIGHT_RING_PROXIMAL(vrmName = "rightRingProximal", pmxEnglish = "RightRingFinger1", pmxJapanese = "右薬指１"),
    RIGHT_RING_INTERMEDIATE(
        vrmName = "rightRingIntermediate",
        pmxEnglish = "RightRingFinger2",
        pmxJapanese = "右薬指２"
    ),
    RIGHT_RING_DISTAL(vrmName = "rightRingDistal", pmxEnglish = "RightRingFinger3", pmxJapanese = "右薬指３"),
    RIGHT_LITTLE_PROXIMAL(vrmName = "rightLittleProximal", pmxEnglish = "RightPinky1", pmxJapanese = "右小指１"),
    RIGHT_LITTLE_INTERMEDIATE(vrmName = "rightLittleIntermediate", pmxEnglish = "RightPinky2", pmxJapanese = "右小指２"),
    RIGHT_LITTLE_DISTAL(vrmName = "rightLittleDistal", pmxEnglish = "RightPinky3", pmxJapanese = "右小指３");

    companion object {
        private val vrmNameMap = entries.associateBy { it.vrmName?.lowercase() }
        private val pmxEnglishMap = entries.associateBy { it.pmxEnglish?.lowercase() }
        private val pmxJapaneseMap = entries.associateBy { it.pmxJapanese?.lowercase() }

        fun fromVrmName(name: String): HumanoidTag? = vrmNameMap[name.lowercase()]
        fun fromPmxEnglish(name: String): HumanoidTag? = pmxEnglishMap[name.lowercase()]
        fun fromPmxJapanese(name: String): HumanoidTag? = pmxJapaneseMap[name.lowercase()]

        /**
         * The standard Mixamo skeleton. A tag maps to one or more names: stock Mixamo calls the third spine link
         * "Spine1", while arms.glb — and therefore every baked clip — calls it "Chest". Both forms resolve.
         */
        val mixamoNames: Map<HumanoidTag, List<String>> = mapOf(
            HIPS to listOf("Hips"),
            SPINE to listOf("Spine"),
            CHEST to listOf("Chest", "Spine1"),
            UPPER_CHEST to listOf("UpperChest", "Spine2"),
            NECK to listOf("Neck"),
            HEAD to listOf("Head"),
            LEFT_SHOULDER to listOf("LeftShoulder"),
            LEFT_UPPER_ARM to listOf("LeftArm"),
            LEFT_LOWER_ARM to listOf("LeftForeArm"),
            LEFT_HAND to listOf("LeftHand"),
            RIGHT_SHOULDER to listOf("RightShoulder"),
            RIGHT_UPPER_ARM to listOf("RightArm"),
            RIGHT_LOWER_ARM to listOf("RightForeArm"),
            RIGHT_HAND to listOf("RightHand"),
            LEFT_UPPER_LEG to listOf("LeftUpLeg"),
            LEFT_LOWER_LEG to listOf("LeftLeg"),
            LEFT_FOOT to listOf("LeftFoot"),
            LEFT_TOES to listOf("LeftToeBase"),
            RIGHT_UPPER_LEG to listOf("RightUpLeg"),
            RIGHT_LOWER_LEG to listOf("RightLeg"),
            RIGHT_FOOT to listOf("RightFoot"),
            RIGHT_TOES to listOf("RightToeBase"),
        )

        private val mixamoNameMap = mixamoNames.flatMap { (tag, names) -> names.map { it.lowercase() to tag } }
            .toMap()

        private const val MIXAMO_PREFIX = "mixamorig_"

        /**
         * Resolves a Mixamo bone, in either separator form (`mixamorig:Head` from glTF, `mixamorig_Head` from the
         * Godot bake). Only the prefixed reading resolves: a bare `LeftLeg` means the shin to Mixamo and the thigh to
         * PMX, so unprefix names go through [fromBoneName], which tries the PMX reading first.
         */
        fun fromMixamoName(name: String): HumanoidTag? {
            val normalized = name.replace(':', '_')
            val at = normalized.lastIndexOf(MIXAMO_PREFIX, ignoreCase = true)
            if (at < 0) return null
            return mixamoNameMap[normalized.substring(at + MIXAMO_PREFIX.length).lowercase()]
        }

        /** `腕.L`, `Arm.L`, `親指１.L.001` — the side rides on a suffix instead of a 左/右 prefix. */
        private val MMD_SIDE_SUFFIX = Regex("""^(.+?)\s*[._-]\s*([LlRr])$""")

        /** Blender appends `.001`, `.002`, … to duplicated bone names. */
        private val DUPLICATE_SUFFIX = Regex("""\.\d{3}$""")

        /**
         * MMD rigs spell the same deform bone several ways. The toe is the one that varies: the PMX reference calls
         * it つま先, while MMD model rigs ship 足先 / 足先EX (the extended tip that ground-alignment uses). Both mean
         * "the ball of the foot" here, and the ordered preference picks 足先EX ahead of the rarer plain 足先.
         */
        private val MMD_BASE_ALIASES = mapOf(
            "足先EX" to "つま先",
            "足先" to "つま先",
        )

        private val AUTO_RIG_PRO_CENTER = mapOf(
            "root.x" to HIPS,
            "spine_01.x" to SPINE,
            "spine_02.x" to CHEST,
            "spine_03.x" to UPPER_CHEST,
            "neck.x" to NECK,
            "head.x" to HEAD,
        )

        private val AUTO_RIG_PRO_SIDE = mapOf(
            "arm_fk" to (LEFT_UPPER_ARM to RIGHT_UPPER_ARM),
            "arm_stretch" to (LEFT_UPPER_ARM to RIGHT_UPPER_ARM),
            "forearm_fk" to (LEFT_LOWER_ARM to RIGHT_LOWER_ARM),
            "forearm_stretch" to (LEFT_LOWER_ARM to RIGHT_LOWER_ARM),
            "hand" to (LEFT_HAND to RIGHT_HAND),
            "thigh_fk" to (LEFT_UPPER_LEG to RIGHT_UPPER_LEG),
            "thigh_stretch" to (LEFT_UPPER_LEG to RIGHT_UPPER_LEG),
            "leg_fk" to (LEFT_LOWER_LEG to RIGHT_LOWER_LEG),
            "leg_stretch" to (LEFT_LOWER_LEG to RIGHT_LOWER_LEG),
            "foot" to (LEFT_FOOT to RIGHT_FOOT),
            "toes_01" to (LEFT_TOES to RIGHT_TOES),
        )

        /**
         * Resolves a bone from whichever naming scheme it carries: VRM, PMX (English or Japanese), Mixamo,
         * Auto-Rig Pro (`root.x`, `arm_fk.l`, `thigh_fk.r`), or the MMD-with-side-suffix style that every rig
         * exported out of Blender's MMD importer uses.
         *
         * MMD names its limbs with a 左/右 prefix, but the `.L`/`.R` suffix style says the same thing the other way
         * round, so the base name is re-tried under each prefix. Base names that are not standard deform bones — the
         * twist bones (腕捩), the clothing and helper bones (腰キャンセル, 胸1) — stay unresolved and undriven.
         */
        fun fromBoneName(name: String): HumanoidTag? =
            fromVrmName(name)
                ?: fromPmxEnglish(name)
                ?: fromPmxJapanese(name)
                ?: fromMixamoName(name)
                ?: fromAutoRigProName(name)
                ?: fromMmdSideName(name)

        private fun fromAutoRigProName(name: String): HumanoidTag? {
            val cleaned = name.replace(DUPLICATE_SUFFIX, "").lowercase()
            AUTO_RIG_PRO_CENTER[cleaned]?.let { return it }
            val match = MMD_SIDE_SUFFIX.matchEntire(cleaned) ?: return null
            val pair = AUTO_RIG_PRO_SIDE[match.groupValues[1]] ?: return null
            return if (match.groupValues[2].equals("l", ignoreCase = true)) pair.first else pair.second
        }

        private fun fromMmdSideName(name: String): HumanoidTag? {
            val match = MMD_SIDE_SUFFIX.matchEntire(name.replace(DUPLICATE_SUFFIX, "")) ?: return null
            val base = match.groupValues[1]
            val side = match.groupValues[2]
            val prefix = if (side.equals("l", ignoreCase = true)) "左" else "右"
            val english = if (side.equals("l", ignoreCase = true)) "left" else "right"
            return fromPmxJapanese(prefix + base)
                ?: fromPmxEnglish(english + base)
                ?: MMD_BASE_ALIASES[base]?.let { alias ->
                    fromPmxJapanese(prefix + alias) ?: fromPmxEnglish(english + alias)
                }
        }
    }
}
