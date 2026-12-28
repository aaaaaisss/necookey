package com.kazumaproject.markdownhelperkeyboard.converter.quality

import com.kazumaproject.markdownhelperkeyboard.converter.graph.DialectInflectionNodes
import com.kazumaproject.markdownhelperkeyboard.converter.graph.KanaDialectNodes
import com.kazumaproject.markdownhelperkeyboard.converter.graph.LongVowelNodes
import com.kazumaproject.markdownhelperkeyboard.converter.graph.RenyouMotionNodes
import com.kazumaproject.markdownhelperkeyboard.converter.graph.SystemDictionaryErrata
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.PosPairPenalty
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.TsugihagiKanaRepair

/** 評価用: 変換の調整値をキーで切り替える（SumireNbestDumpTest の NK_CONFIGS）。reset() で既定値に戻す。 */
internal object ConversionKnobs {
    /** 学習（2026-12-06）: 差し替える LM 表のパス、左文脈を使うか。 */
    var lmPath: String? = null
    var lctx: Boolean = false

    fun reset() {
        lmPath = null
        lctx = false
        com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LearnedCost.table = null
        com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LatticeLmCost.leftContext = null
        DialectInflectionNodes.enabled = true
        DialectInflectionNodes.suffixCost = DialectInflectionNodes.DEFAULT_SUFFIX_COST
        KanaDialectNodes.enabled = true
        KanaDialectNodes.penalty = KanaDialectNodes.DEFAULT_PENALTY
        PosPairPenalty.haMergePenalty = PosPairPenalty.HA_MERGE_PENALTY
        PosPairPenalty.haMergeTimeOnly = false
        PosPairPenalty.eosNounPenalty = PosPairPenalty.EOS_NOUN_PENALTY
        PosPairPenalty.eosNounMaxYomi = 3
        SystemDictionaryErrata.enabled = true
        DialectInflectionNodes.lmStemEnabled = true
        TsugihagiKanaRepair.position = TsugihagiKanaRepair.DEFAULT_POSITION
        TsugihagiKanaRepair.minWordCost = TsugihagiKanaRepair.DEFAULT_MIN_WORD_COST
        TsugihagiKanaRepair.maxPieceYomi = TsugihagiKanaRepair.DEFAULT_MAX_PIECE_YOMI
        TsugihagiKanaRepair.minRun = 2
        TsugihagiKanaRepair.pairExempt = 0
        com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LatticeLmCost.scale = 1f
        com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LatticeLmCost.rareMode = 0
        com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LatticeLmCost.rareCost = 6000
        com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LatticeLmCost.rareLen = 3
        com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LatticeLmCost.rarePen = 1000
        com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LatticeLmCost.uniBeta = 1f
        com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LatticeLmCost.muScale = 1f
        com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LatticeLmCost.oovSplit = com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LatticeLmCost.DEFAULT_OOV_SPLIT
        com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ParticleDropConnection.penalty = com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ParticleDropConnection.DEFAULT_PENALTY
        com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ParticleDropConnection.includeNonIndependent = 1
        LongVowelNodes.enabled = true
        LongVowelNodes.penalty = LongVowelNodes.DEFAULT_PENALTY
        RenyouMotionNodes.enabled = true
        RenyouMotionNodes.penalty = RenyouMotionNodes.DEFAULT_PENALTY
        DialectInflectionNodes.potentialNegativeEnabled = true
        DialectInflectionNodes.plainNegativeEnabled = true
        com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.SumireLmGate.guards1107 = true
        com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ContextRules.iuPenalty = com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ContextRules.DEFAULT_IU_PENALTY
        com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ContextRules.timeFollowBonus = com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ContextRules.DEFAULT_TIME_FOLLOW_BONUS
        com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath.digitCounterLicense = true
        com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ContextRules.senPenalty = com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ContextRules.DEFAULT_SEN_PENALTY
        com.kazumaproject.markdownhelperkeyboard.converter.graph.SupplementLexicon.enabled = true
        com.kazumaproject.markdownhelperkeyboard.converter.graph.SupplementLexicon.vocab1213 = true
        com.kazumaproject.markdownhelperkeyboard.converter.graph.SupplementLexicon.slang1215 = true
        SystemDictionaryErrata.oddPenalty = 0
        SystemDictionaryErrata.oddKana = 0
        SystemDictionaryErrata.oddPenaltyB = 0
        com.kazumaproject.markdownhelperkeyboard.converter.graph.GraphBuilder.dedupKeyV2 = true
        com.kazumaproject.markdownhelperkeyboard.converter.graph.GraphBuilder.kanaSpanNodes = false
        com.kazumaproject.markdownhelperkeyboard.converter.graph.GraphBuilder.kanaSpanBase = 20000
        com.kazumaproject.markdownhelperkeyboard.converter.graph.GraphBuilder.kanaSpanPerChar = 2000
        com.kazumaproject.markdownhelperkeyboard.converter.graph.GraphBuilder.kanaSpanKataExtra = 500
        com.kazumaproject.markdownhelperkeyboard.converter.graph.GraphBuilder.kanaSpanParticlePenalty = 3000
        com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.SumireLmGate.poolDiversity = false
        com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.SumireLmGate.poolSize = com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.SumireLmGate.POOL_SIZE
        com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.SumireLmGate.expressionBankWeight = 0.0
        com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath.connScalePermille = 1000
        com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath.wordScalePermille = 1000
        com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath.unknownOffset = 0
        com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath.systemOffset = 0
        com.kazumaproject.markdownhelperkeyboard.converter.graph.GraphBuilder.kanaSpanExprOnly = false
        com.kazumaproject.markdownhelperkeyboard.converter.graph.GraphBuilder.kanaSpanExprBase = 9000
        com.kazumaproject.markdownhelperkeyboard.converter.graph.GraphBuilder.kanaSpanExprPerChar = 800
        com.kazumaproject.markdownhelperkeyboard.converter.graph.ContextLexicon.kanaAfterKanjiCompoundEnabled = false
        com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath.beamCapOverride = 0
        com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath.beamStratifyMode = 0
        com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath.beamStratifyQuota = 1
        com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath.beamStratifyMaxExtra = 20
        com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath.beamStratifyReserve = 8
        com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath.beamStratifyKey = 0
        com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath.enumCap = 64
        com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath.enumNoEarlyStop = false
        com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath.enumRankMode = 0
        com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath.enumRankBonus = 3000
        com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.SumireLmGate.poolDiversityCandidates =
            com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.SumireLmGate.POOL_CANDIDATES
        com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.SumireLmGate.poolDiversityFrameScale = 0
        com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath.enumStateK = 0
        com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath.enumStateKey = 0
    }

    fun set(key: String, value: String) {
        when (key) {
            "dinf" -> DialectInflectionNodes.enabled = value == "1"
            "dcost" -> DialectInflectionNodes.suffixCost = value.toInt()
            "nucost" -> DialectInflectionNodes.nuExtraCost = value.toInt()
            "lmtail" -> DialectInflectionNodes.lmTailEnabled = value == "1"
            "kdia" -> KanaDialectNodes.enabled = value == "1"
            "kpen" -> KanaDialectNodes.penalty = value.toInt()
            "ha" -> PosPairPenalty.haMergePenalty = value.toInt()
            "eosn" -> PosPairPenalty.eosNounPenalty = value.toInt()
            "eosy" -> PosPairPenalty.eosNounMaxYomi = value.toInt()
            "hat" -> PosPairPenalty.haMergeTimeOnly = value == "1"
            "err" -> SystemDictionaryErrata.enabled = value == "1"
            "oddb" -> {
                SystemDictionaryErrata.oddPenaltyB = value.toInt()
                System.getenv("NK_ODDREAD_B")?.takeIf { it.isNotBlank() }?.let { p -> java.io.File(p).inputStream().use { SystemDictionaryErrata.loadOddB(it) } }
            }
            "oddk" -> SystemDictionaryErrata.oddKana = value.toInt()
            "odd" -> {
                SystemDictionaryErrata.oddPenalty = value.toInt()
                System.getenv("NK_ODDREAD")?.takeIf { it.isNotBlank() }?.let { p -> java.io.File(p).inputStream().use { SystemDictionaryErrata.loadOdd(it) } }
            }
            "dep" -> {
                com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.DependencyCue.weight = value.toDouble() / 100.0
                System.getenv("NK_DEPCUE")?.takeIf { it.isNotBlank() }?.let { p -> com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.DependencyCue.loadFile(java.io.File(p)) }
            }
            "topic" -> {
                // topic=0 で切る、topic=<重み×100>。表は NK_TOPIC（topic.nkt、または words.txt と vec.i8 のある dir）。
                val t = com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.TopicCue
                t.weight = value.toDouble() / 100.0
                System.getenv("NK_TOPIC")?.takeIf { it.isNotBlank() }?.let { p -> t.loadDir(java.io.File(p)) }
            }
            "disc" -> {
                // disc=0 で切る、disc=<百分の一> でマージン。表は NK_DISC（dv.i8 と dv.tsv のある dir）。
                val d = com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.DiscRerank
                d.enabled = value != "0"
                if (value != "0" && value != "1") d.margin = value.toDouble() / 100.0
                System.getenv("NK_DISC")?.takeIf { it.isNotBlank() }?.let { p -> d.loadDir(java.io.File(p)) }
            }
            "lat" -> {
                // lat=0 でラティス 1 位を守る道を切る、lat=<百分の一> でマージン（既定 200）。
                val d = com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.DiscRerank
                d.latMargin = if (value == "0") Double.NaN else value.toDouble() / 100.0
            }
            "lms" -> DialectInflectionNodes.lmStemEnabled = value == "1"
            "tp" -> TsugihagiKanaRepair.position = value.toInt()
            "tc" -> TsugihagiKanaRepair.minWordCost = value.toInt()
            "ty" -> TsugihagiKanaRepair.maxPieceYomi = value.toInt()
            "tr" -> TsugihagiKanaRepair.minRun = value.toInt()
            "tpair" -> TsugihagiKanaRepair.pairExempt = value.toInt()
            "lms2" -> com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LatticeLmCost.scale = value.toFloat()
            "rm2" -> com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LatticeLmCost.rareMode = value.toInt()
            "rc" -> com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LatticeLmCost.rareCost = value.toInt()
            "rl" -> com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LatticeLmCost.rareLen = value.toInt()
            "rp" -> com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LatticeLmCost.rarePen = value.toInt()
            "ub" -> com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LatticeLmCost.uniBeta = value.toFloat()
            "mus" -> com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LatticeLmCost.muScale = value.toFloat()
            "udn" -> com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LatticeLmCost.userDictNeutral = value == "1"
            "oov" -> com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LatticeLmCost.oovSplit = value.toInt()
            "pd" -> com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ParticleDropConnection.penalty = value.toInt()
            "pdn" -> com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ParticleDropConnection.includeNonIndependent = value.toInt()
            "lv" -> LongVowelNodes.enabled = value == "1"
            "lvp" -> LongVowelNodes.penalty = value.toInt()
            "rm" -> RenyouMotionNodes.enabled = value == "1"
            "rmp" -> RenyouMotionNodes.penalty = value.toInt()
            "ren" -> DialectInflectionNodes.potentialNegativeEnabled = value == "1"
            "neg" -> DialectInflectionNodes.plainNegativeEnabled = value == "1"
            "gg" -> com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.SumireLmGate.guards1107 = value == "1"
            "iu" -> com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ContextRules.iuPenalty = value.toInt()
            "tfb" -> com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ContextRules.timeFollowBonus = value.toInt()
            "dlic" -> com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath.digitCounterLicense = value == "1"
            "sen" -> com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ContextRules.senPenalty = value.toInt()
            "kadj" -> com.kazumaproject.markdownhelperkeyboard.converter.graph.KatakanaStemAdjective.enabled = value == "1"
            "kadjm" -> com.kazumaproject.markdownhelperkeyboard.converter.graph.KatakanaStemAdjective.margin = value.toInt()
            "sup1213" -> com.kazumaproject.markdownhelperkeyboard.converter.graph.SupplementLexicon.entries1213 = value == "1"
            "voc1213" -> com.kazumaproject.markdownhelperkeyboard.converter.graph.SupplementLexicon.vocab1213 = value == "1"
            "slang1215" -> com.kazumaproject.markdownhelperkeyboard.converter.graph.SupplementLexicon.slang1215 = value == "1"
            "nkyu" -> com.kazumaproject.markdownhelperkeyboard.converter.graph.NumberCounterNodes.kyuCounter = value == "1"
            "ntw" -> com.kazumaproject.markdownhelperkeyboard.converter.graph.NumberCounterNodes.dictTwins = value == "1"
            "ntwx" -> com.kazumaproject.markdownhelperkeyboard.converter.graph.NumberCounterNodes.dictTwinExtra = value.toInt()
            "sup" -> com.kazumaproject.markdownhelperkeyboard.converter.graph.SupplementLexicon.enabled = value == "1"
            "learn" -> com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LearnedCost.table =
                java.io.File(value).inputStream().use { com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LearnedCost.load(it) }
            "lm" -> lmPath = value
            "lctx" -> lctx = value == "1"
            "ng" -> com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.SumireLmGate.numberGuard = value == "1"
            "pg" -> com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.SumireLmGate.properNounGuard = value == "1"
            "pgm" -> com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.SumireLmGate.properNounGuardMargin = value.toDouble()
            "enumcap" -> com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath.enumCap = value.toInt()
            "dedup2" -> com.kazumaproject.markdownhelperkeyboard.converter.graph.GraphBuilder.dedupKeyV2 = value == "1"
            "kana" -> com.kazumaproject.markdownhelperkeyboard.converter.graph.GraphBuilder.kanaSpanNodes = value == "1"
            "kanabase" -> com.kazumaproject.markdownhelperkeyboard.converter.graph.GraphBuilder.kanaSpanBase = value.toInt()
            "kanaper" -> com.kazumaproject.markdownhelperkeyboard.converter.graph.GraphBuilder.kanaSpanPerChar = value.toInt()
            "kanakata" -> com.kazumaproject.markdownhelperkeyboard.converter.graph.GraphBuilder.kanaSpanKataExtra = value.toInt()
            "kanapen" -> com.kazumaproject.markdownhelperkeyboard.converter.graph.GraphBuilder.kanaSpanParticlePenalty = value.toInt()
            "poolsize" -> com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.SumireLmGate.poolSize = value.toInt()
            "div" -> com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.SumireLmGate.poolDiversity = value == "1"
            "expr" -> com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.SumireLmGate.expressionBankWeight = value.toDouble()
            "conn" -> com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath.connScalePermille = value.toInt()
            "word" -> com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath.wordScalePermille = value.toInt()
            "unko" -> com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath.unknownOffset = value.toInt()
            "syso" -> com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath.systemOffset = value.toInt()
            "kexpr" -> com.kazumaproject.markdownhelperkeyboard.converter.graph.GraphBuilder.kanaSpanExprOnly = value == "1"
            "kexprbase" -> com.kazumaproject.markdownhelperkeyboard.converter.graph.GraphBuilder.kanaSpanExprBase = value.toInt()
            "kexprper" -> com.kazumaproject.markdownhelperkeyboard.converter.graph.GraphBuilder.kanaSpanExprPerChar = value.toInt()
            "hexpr" -> com.kazumaproject.markdownhelperkeyboard.converter.graph.ContextLexicon.kanaAfterKanjiCompoundEnabled = value == "1"
            "beamcap" -> com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath.beamCapOverride = value.toInt()
            "beamstrat" -> com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath.beamStratifyMode = value.toInt()
            "beamquota" -> com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath.beamStratifyQuota = value.toInt()
            "beamextra" -> com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath.beamStratifyMaxExtra = value.toInt()
            "beamreserve" -> com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath.beamStratifyReserve = value.toInt()
            "beamkey" -> com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath.beamStratifyKey = value.toInt()
            "enumnostop" -> com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath.enumNoEarlyStop = value == "1"
            "ngrank" -> com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath.enumRankMode = value.toInt()
            "ngbonus" -> com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath.enumRankBonus = value.toInt()
            "divcand" -> com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.SumireLmGate.poolDiversityCandidates = value.toInt()
            "divscale" -> com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.SumireLmGate.poolDiversityFrameScale = value.toInt()
            "enumstatek" -> com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath.enumStateK = value.toInt()
            "enumstatekey" -> com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath.enumStateKey = value.toInt()
            else -> error("unknown knob $key")
        }
    }

    fun describe(): String =
        "dinf=${DialectInflectionNodes.enabled} dcost=${DialectInflectionNodes.suffixCost} kdia=${KanaDialectNodes.enabled} " +
            "kpen=${KanaDialectNodes.penalty} ha=${PosPairPenalty.haMergePenalty} hat=${PosPairPenalty.haMergeTimeOnly} err=${SystemDictionaryErrata.enabled} " +
            "lms=${DialectInflectionNodes.lmStemEnabled} tp=${TsugihagiKanaRepair.position} tc=${TsugihagiKanaRepair.minWordCost} " +
            "ty=${TsugihagiKanaRepair.maxPieceYomi} tr=${TsugihagiKanaRepair.minRun} lv=${LongVowelNodes.enabled}/${LongVowelNodes.penalty} " +
            "rm=${RenyouMotionNodes.enabled}/${RenyouMotionNodes.penalty} " +
            "iu=${com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ContextRules.iuPenalty} tfb=${com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ContextRules.timeFollowBonus} " +
            "sen=${com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ContextRules.senPenalty} dlic=${com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath.digitCounterLicense} " +
            "sup=${com.kazumaproject.markdownhelperkeyboard.converter.graph.SupplementLexicon.enabled} learn=${com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LearnedCost.table != null} lm=$lmPath lctx=$lctx"
}
