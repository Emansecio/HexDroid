package io.emansec.hex

import io.emansec.hex.asr.SessionPcmQueue
import io.emansec.hex.asr.TinyAsrTranscriptAccumulator
import io.emansec.hex.data.LexiconSnapshot
import io.emansec.hex.data.PersonalLexiconLogic
import io.emansec.hex.service.CapitalizationContext
import io.emansec.hex.service.HexAccessibilityService
import io.emansec.hex.service.TextInjector
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HexCoreLogicTest {

    @Test
    fun tinyAsrAccumulator_handlesStreamingPartialsCommitsAndParagraphReplace() {
        val acc = TinyAsrTranscriptAccumulator()

        assertFalse(acc.applyEventsJson("[]"))
        assertTrue(
            acc.applyEventsJson(
                """[{"type":"partial","open":[{"text":"Fala","start":0.10,"end":0.40}],"tail":[{"text":"Thiago...","start":0.42,"end":0.85}]}]"""
            )
        )
        assertEquals("Fala Thiago...", acc.buildLivePreview())

        acc.applyEventsJson(
            """[{"type":"commit","words":[{"text":"Fala,","start":0.10,"end":0.42},{"text":"Thiago.","start":0.45,"end":0.90}]},{"type":"partial","open":[{"text":"Tudo","start":1.00,"end":1.30}],"tail":[]}]"""
        )
        assertEquals("Fala, Thiago. Tudo", acc.buildLivePreview())

        // At finish, tinypar emits replace with \n\n join=true paragraph token
        acc.applyEventsJson(
            """[{"type":"replace","words":[{"text":"Fala,","start":0.10,"end":0.42},{"text":"Thiago.","start":0.45,"end":0.90},{"text":"\n\n","start":0.90,"end":1.00,"join":true},{"text":"Tudo","start":1.00,"end":1.30},{"text":"certo?","start":1.32,"end":1.70}]}]"""
        )
        assertEquals("Fala, Thiago.\n\nTudo certo?", acc.buildFinalText())
    }

    @Test
    fun tinyAsrAccumulator_stripsMidBreathCutoffEllipsis() {
        val acc = TinyAsrTranscriptAccumulator()
        acc.applyEventsJson(
            """[{"type":"commit","words":[{"text":"Testando","start":0.1,"end":0.4},{"text":"push","start":0.4,"end":0.6},{"text":"to","start":0.6,"end":0.7},{"text":"talk...","start":0.7,"end":1.0}]},{"type":"eou","at":1.0,"p":0.22}]"""
        )
        assertEquals("Testando push to talk", acc.buildFinalText(cleanTrailingCutoff = true))
    }

    @Test
    fun textInjector_ignoresHintPlaceholderAndSplicesAtCursorWithSmartSpaces() {
        // Hint text ("Mensagem") must never be concatenated with dictated speech
        val (fromHint, hintCaret) = TextInjector.spliceDictatedText(
            existingText = "Mensagem",
            isShowingHint = true,
            selectionStart = 0,
            selectionEnd = 0,
            dictatedText = "Bom dia pessoal"
        )
        assertEquals("Bom dia pessoal", fromHint)
        assertEquals(15, hintCaret)

        // Append after non-whitespace word adds smart leading space
        val (appended, appendCaret) = TextInjector.spliceDictatedText(
            existingText = "Oi",
            isShowingHint = false,
            selectionStart = 2,
            selectionEnd = 2,
            dictatedText = "tudo bem?"
        )
        assertEquals("Oi tudo bem?", appended)
        assertEquals(12, appendCaret)

        // Mid-sentence cursor splice adds spaces on both sides without corrupting suffix
        val (midSpliced, midCaret) = TextInjector.spliceDictatedText(
            existingText = "Vamos hoje",
            isShowingHint = false,
            selectionStart = 5,
            selectionEnd = 5,
            dictatedText = "fechar o deploy"
        )
        assertEquals("Vamos fechar o deploy hoje", midSpliced)
        assertEquals(21, midCaret)
    }

    @Test
    fun textInjector_appliesContextualCapitalizationForStartSentenceParagraphAndContinuation() {
        // 1. Empty field / hint -> starts uppercase
        val (emptyField, _) = TextInjector.spliceDictatedText(
            existingText = "",
            isShowingHint = false,
            selectionStart = 0,
            selectionEnd = 0,
            dictatedText = "bom dia pessoal"
        )
        assertEquals("Bom dia pessoal", emptyField)

        // 2. After sentence-ending punctuation -> starts uppercase
        val (afterPeriod, _) = TextInjector.spliceDictatedText(
            existingText = "Cheguei agora.",
            isShowingHint = false,
            selectionStart = 14,
            selectionEnd = 14,
            dictatedText = "vamos começar?"
        )
        assertEquals("Cheguei agora. Vamos começar?", afterPeriod)

        val (afterQuestionSpace, _) = TextInjector.spliceDictatedText(
            existingText = "Tudo certo? ",
            isShowingHint = false,
            selectionStart = 12,
            selectionEnd = 12,
            dictatedText = "por aqui sim"
        )
        assertEquals("Tudo certo? Por aqui sim", afterQuestionSpace)

        // 3. After paragraph newline -> starts uppercase with no extra leading space
        val (afterParagraph, _) = TextInjector.spliceDictatedText(
            existingText = "Primeiro parágrafo.\n\n",
            isShowingHint = false,
            selectionStart = 21,
            selectionEnd = 21,
            dictatedText = "segundo parágrafo começa aqui"
        )
        assertEquals("Primeiro parágrafo.\n\nSegundo parágrafo começa aqui", afterParagraph)

        // 4. Mid-sentence continuation -> starts lowercase, while internal sentences/paragraphs capitalize
        val (continuation, _) = TextInjector.spliceDictatedText(
            existingText = "Eu acho que",
            isShowingHint = false,
            selectionStart = 11,
            selectionEnd = 11,
            dictatedText = "Isso funciona bem. depois testamos no chat.\nnovo parágrafo"
        )
        assertEquals(
            "Eu acho que isso funciona bem. Depois testamos no chat.\nNovo parágrafo",
            continuation
        )

        // 5. After comma -> continues lowercase
        val (afterComma, _) = TextInjector.spliceDictatedText(
            existingText = "Oi,",
            isShowingHint = false,
            selectionStart = 3,
            selectionEnd = 3,
            dictatedText = "Tudo bem?"
        )
        assertEquals("Oi, tudo bem?", afterComma)

        // 6. Mid-sentence splice before lowercase suffix strips stray auto-period
        val (midSentenceAutoDot, _) = TextInjector.spliceDictatedText(
            existingText = "Vamos hoje",
            isShowingHint = false,
            selectionStart = 5,
            selectionEnd = 5,
            dictatedText = "Fechar o deploy."
        )
        assertEquals("Vamos fechar o deploy hoje", midSentenceAutoDot)

        // 7. Preserves acronyms, CamelCase brands, and English pronoun "I" during continuation
        val (acronymPreserved, _) = TextInjector.spliceDictatedText(
            existingText = "Estou usando",
            isShowingHint = false,
            selectionStart = 12,
            selectionEnd = 12,
            dictatedText = "WhatsApp e API do Android"
        )
        assertEquals("Estou usando WhatsApp e API do Android", acronymPreserved)

        val (englishI, _) = TextInjector.spliceDictatedText(
            existingText = "Today",
            isShowingHint = false,
            selectionStart = 5,
            selectionEnd = 5,
            dictatedText = "I'm testing live dictation"
        )
        assertEquals("Today I'm testing live dictation", englishI)

        // Ellipsis mid-sentence does not force uppercase on the following word
        val (ellipsisMid, _) = TextInjector.spliceDictatedText(
            existingText = "",
            isShowingHint = false,
            selectionStart = 0,
            selectionEnd = 0,
            dictatedText = "eu pensei... mas acabei indo. depois voltamos"
        )
        assertEquals("Eu pensei... mas acabei indo. Depois voltamos", ellipsisMid)

        // Verify direct context classification edge cases
        assertEquals(CapitalizationContext.SENTENCE_START, TextInjector.detectCapitalizationContext("Olá!\" "))
        assertEquals(CapitalizationContext.SENTENCE_START, TextInjector.detectCapitalizationContext("Linha 1\n"))
        assertEquals(CapitalizationContext.CONTINUATION, TextInjector.detectCapitalizationContext("Texto pré-digitado "))
    }

    @Test
    fun textInjector_stripsWhatsAppPlaceholderEvenWhenIsShowingHintTextIsFalse() {
        // Case 1: Custom EditText reports text="Mensagem" + hintText="Mensagem" with isShowingHint=false
        val (viaHintMatch, caret1) = TextInjector.spliceDictatedText(
            existingText = "Mensagem",
            isShowingHint = false,
            selectionStart = 0,
            selectionEnd = 0,
            dictatedText = "oi tudo bem",
            hintText = "Mensagem"
        )
        assertEquals("Oi tudo bem", viaHintMatch)
        assertEquals(11, caret1)

        // Case 2: Custom EditText reports text="Mensagem", hintText=null, isShowingHint=false, sel=(-1,-1)
        val (viaKnownPlaceholder, caret2) = TextInjector.spliceDictatedText(
            existingText = "Mensagem",
            isShowingHint = false,
            selectionStart = -1,
            selectionEnd = -1,
            dictatedText = "testando no whatsapp",
            hintText = null
        )
        assertEquals("Testando no whatsapp", viaKnownPlaceholder)
        assertEquals(20, caret2)

        // Case 3: Custom EditText exposes placeholder via contentDescription with sel=(0,0)
        val (viaDesc, _) = TextInjector.spliceDictatedText(
            existingText = "Escreva algo",
            isShowingHint = false,
            selectionStart = 0,
            selectionEnd = 0,
            dictatedText = "olá pessoal",
            hintText = null,
            contentDescription = "Escreva algo"
        )
        assertEquals("Olá pessoal", viaDesc)

        // Case 4: User genuinely typed "Mensagem" with cursor at end (sel=8,8) and hintText=null -> keep it!
        val (genuineTyped, _) = TextInjector.spliceDictatedText(
            existingText = "Mensagem",
            isShowingHint = false,
            selectionStart = 8,
            selectionEnd = 8,
            dictatedText = "Enviada agora",
            hintText = null
        )
        assertEquals("Mensagem enviada agora", genuineTyped)
    }

    @Test
    fun sessionPcmQueue_isolatesTokensAndPreservesFifoWhileBounded() {
        val q = SessionPcmQueue(maxBufferedChunks = 3)
        q.enqueue(token = 1L, pcm = floatArrayOf(0.1f), count = 1)
        q.enqueue(token = 2L, pcm = floatArrayOf(0.2f), count = 1)
        q.enqueue(token = 2L, pcm = floatArrayOf(0.3f), count = 1)
        q.enqueue(token = 2L, pcm = floatArrayOf(0.4f), count = 1)

        val drained = mutableListOf<Float>()
        val count = q.drainForToken(token = 2L) { pcm, len ->
            assertEquals(1, len)
            drained.add(pcm[0])
        }
        assertEquals(3, count)
        assertArrayEquals(floatArrayOf(0.2f, 0.3f, 0.4f), drained.toFloatArray(), 1e-6f)

        // Draining stale token yields zero chunks
        val stale = q.drainForToken(token = 1L) { _, _ -> }
        assertEquals(0, stale)
    }

    @Test
    fun sessionPcmQueue_concurrentProducerConsumerPreservesOrderWithoutLoss() {
        val q = SessionPcmQueue(maxBufferedChunks = 500)
        val total = 300
        val received = mutableListOf<Int>()

        val producer = Thread {
            for (i in 0 until total) {
                q.enqueue(token = 7L, pcm = floatArrayOf(i.toFloat()), count = 1)
            }
        }
        val consumer = Thread {
            while (received.size < total) {
                q.drainForToken(token = 7L) { pcm, _ ->
                    received.add(pcm[0].toInt())
                }
                if (received.size < total) Thread.yield()
            }
        }
        producer.start()
        consumer.start()
        producer.join(5_000L)
        consumer.join(5_000L)

        assertEquals(total, received.size)
        for (i in 0 until total) {
            assertEquals(i, received[i])
        }
    }

    @Test
    fun personalLexicon_parsesInputsAppliesExactSpellingAndRespectsWordBoundaries() {
        assertNull(PersonalLexiconLogic.parseUserInput("a"))
        val simple = PersonalLexiconLogic.parseUserInput("  Supabase  ")!!
        assertEquals("Supabase", simple.term)
        assertNull(simple.alias)

        val eqRule = PersonalLexiconLogic.parseUserInput("eman seque = Emansec")!!
        assertEquals("Emansec", eqRule.term)
        assertEquals("eman seque", eqRule.alias)

        val arrowRule = PersonalLexiconLogic.parseUserInput("super base -> Supabase")!!
        assertEquals("Supabase", arrowRule.term)
        assertEquals("super base", arrowRule.alias)

        var snap = LexiconSnapshot()
        snap = PersonalLexiconLogic.upsertSaved(snap, term = "Emansec", alias = "eman seque")
        snap = PersonalLexiconLogic.upsertSaved(snap, term = "Supabase", alias = "super base")
        snap = PersonalLexiconLogic.upsertSaved(snap, term = "API")
        snap = PersonalLexiconLogic.upsertSaved(snap, term = "Claude Code")
        snap = PersonalLexiconLogic.upsertSaved(snap, term = "hex")

        // Alias & casing replacement with strict Unicode word boundaries ("capital" stays untouched!)
        val corrected = PersonalLexiconLogic.applyPreferredSpelling(
            "Hex conecta eman seque com super base usando api na capital e claude code.",
            snap.saved
        )
        assertEquals(
            "Hex conecta Emansec com Supabase usando API na capital e Claude Code.",
            corrected
        )

        // Context payload separates independent saved terms with " | " to avoid fake bigrams
        val payload = PersonalLexiconLogic.buildContextPayload(snap, includeAutoLearned = false)
        assertTrue(payload.title.contains(" | "))
        assertTrue(payload.title.contains("Claude Code"))
        assertTrue(payload.title.contains("Emansec"))
        assertEquals("", payload.caption)

        // Continuation splice preserves saved proper words instead of lowercasing them
        val preserved = PersonalLexiconLogic.extractPreservedProperWords(snap.saved)
        val (spliced, _) = TextInjector.spliceAroundAnchor(
            prefixBeforeCursor = "Estou usando",
            suffixAfterCursor = "",
            dictatedText = "Supabase agora",
            isFinal = true,
            preservedProperWords = preserved
        )
        assertEquals("Estou usando Supabase agora", spliced)
    }

    @Test
    fun personalLexicon_autoLearnsFrequentTermsSkipsStopwordsAndSupportsPromoteAndDismiss() {
        var snap = LexiconSnapshot()
        snap = PersonalLexiconLogic.learnFromTranscript(
            snap,
            "Hoje eu configurei o Kubernetes com FastAPI e ADB para testar tudo.",
            nowMs = 1_000L
        )
        // First mention of rare/CamelCase/acronym goes into description, not caption yet
        val firstPayload = PersonalLexiconLogic.buildContextPayload(snap, includeAutoLearned = true)
        assertEquals("", firstPayload.caption)
        assertTrue(firstPayload.description.contains("Kubernetes"))
        assertTrue(firstPayload.description.contains("FastAPI"))
        assertFalse(firstPayload.description.contains("hoje", ignoreCase = true))
        assertFalse(firstPayload.description.contains("para", ignoreCase = true))

        // Second mention promotes Kubernetes & FastAPI to caption (1.3x tier)
        snap = PersonalLexiconLogic.learnFromTranscript(
            snap,
            "Subi o deploy no Kubernetes usando FastAPI novamente.",
            nowMs = 2_000L
        )
        val secondPayload = PersonalLexiconLogic.buildContextPayload(snap, includeAutoLearned = true)
        assertTrue(secondPayload.caption.contains("Kubernetes"))
        assertTrue(secondPayload.caption.contains("FastAPI"))

        // Promote moves word into saved (2.0x title tier) and removes from learned
        snap = PersonalLexiconLogic.promoteLearnedToSaved(snap, "kubernetes")
        assertTrue(snap.saved.any { it.term == "Kubernetes" })
        assertFalse(snap.learned.any { it.normalizedKey == "kubernetes" })

        // Dismiss removes and prevents future re-learning
        snap = PersonalLexiconLogic.dismissLearned(snap, "fastapi")
        assertFalse(snap.learned.any { it.normalizedKey == "fastapi" })
        snap = PersonalLexiconLogic.learnFromTranscript(snap, "FastAPI FastAPI FastAPI", nowMs = 3_000L)
        assertFalse(snap.learned.any { it.normalizedKey == "fastapi" })

        // Candidate extractor skips stopwords and already saved terms
        val candidates = PersonalLexiconLogic.extractCandidateWords(
            "Para testar Kubernetes com Cloudflare e Antigravity hoje.",
            alreadySavedTerms = setOf("Kubernetes")
        )
        assertTrue("Cloudflare" in candidates)
        assertTrue("Antigravity" in candidates)
        assertFalse("Kubernetes" in candidates)
        assertFalse(candidates.any { it.equals("Para", ignoreCase = true) })
    }

    @Test
    fun automaticCorrectionLearner_capturesPhoneticFixesRejectsMindChangesAndUsesContext() {
        var snap = LexiconSnapshot()

        // 1. Real ASR mishearings edited before sending are learned automatically
        snap = PersonalLexiconLogic.recordAutomaticCorrections(
            current = snap,
            dictatedText = "Vou subir o projeto no super base hoje.",
            editedText = "Vou subir o projeto no Supabase hoje.",
            nowMs = 1_000L
        )
        snap = PersonalLexiconLogic.recordAutomaticCorrections(
            current = snap,
            dictatedText = "Estou testando o clode na eman seque.",
            editedText = "Estou testando o Claude na Emansec.",
            nowMs = 2_000L
        )

        assertTrue(snap.autoCorrections.any { it.wrongPhrase == "super base" && it.rightPhrase == "Supabase" && !it.requiresContext })
        assertTrue(snap.autoCorrections.any { it.wrongPhrase == "clode" && it.rightPhrase == "Claude" && !it.requiresContext })
        assertTrue(snap.autoCorrections.any { it.wrongPhrase == "eman seque" && it.rightPhrase == "Emansec" && !it.requiresContext })

        // Learned corrections immediately fix future dictations AND enter TinyASR's title tier
        val fixed = PersonalLexiconLogic.applyPreferredSpelling(
            text = "Abri o clode conectado no super base da eman seque.",
            saved = snap.saved,
            autoCorrections = snap.autoCorrections,
            learned = snap.learned
        )
        assertEquals("Abri o Claude conectado no Supabase da Emansec.", fixed)

        val payload = PersonalLexiconLogic.buildContextPayload(
            snapshot = snap,
            includeAutoLearned = true,
            fieldContextText = "Revisando o Worker do Cloudflare antes do deploy"
        )
        assertTrue(payload.title.contains("Supabase"))
        assertTrue(payload.title.contains("Claude"))
        assertTrue(payload.title.contains("Emansec"))
        assertTrue(payload.description.contains("Cloudflare"))

        // 2. Semantic mind-changes & full rewrites are cleanly rejected (zero junk rules)
        val beforeJunk = snap.autoCorrections.size
        snap = PersonalLexiconLogic.recordAutomaticCorrections(
            current = snap,
            dictatedText = "Vamos fechar isso amanhã em casa.",
            editedText = "Vamos fechar isso quinta no escritório.",
            nowMs = 3_000L
        )
        snap = PersonalLexiconLogic.recordAutomaticCorrections(
            current = snap,
            dictatedText = "Bom dia tudo bem com você",
            editedText = "Mudei completamente de ideia sobre o contrato",
            nowMs = 4_000L
        )
        assertEquals(beforeJunk, snap.autoCorrections.size)

        // 3. Medium-confidence fix scopes to surrounding context on hit 1, promotes to global on hit 2
        snap = PersonalLexiconLogic.recordAutomaticCorrections(
            current = snap,
            dictatedText = "Migrei a tabela do banco para o pos gris.",
            editedText = "Migrei a tabela do banco para o Postgres.",
            nowMs = 5_000L
        )
        val pgRule = snap.autoCorrections.firstOrNull { it.rightPhrase == "Postgres" }
        assertTrue(pgRule != null)

        // Even with context-gated rule, works when surrounding field prefix provides context ("tabela")
        val withFieldCtx = PersonalLexiconLogic.applyPreferredSpelling(
            text = "subindo no pos gris",
            saved = snap.saved,
            autoCorrections = snap.autoCorrections,
            learned = snap.learned,
            surroundingContext = "A tabela do banco está"
        )
        assertEquals("subindo no Postgres", withFieldCtx)

        // 4. Compound-split rescue heals "fast api" -> "FastAPI" and "git hub" -> "GitHub" without alias
        snap = PersonalLexiconLogic.upsertSaved(snap, term = "FastAPI")
        snap = PersonalLexiconLogic.upsertSaved(snap, term = "GitHub")
        val fused = PersonalLexiconLogic.applyPreferredSpelling(
            text = "Subi o serviço em fast api direto no git hub.",
            saved = snap.saved,
            autoCorrections = snap.autoCorrections,
            learned = snap.learned
        )
        assertEquals("Subi o serviço em FastAPI direto no GitHub.", fused)

        // 5. Per-app context boosts app-specific rare terms into caption
        snap = PersonalLexiconLogic.learnFromTranscript(
            current = snap,
            transcript = "Rodando Terraform no Proxmox agora.",
            targetPackage = "com.termux",
            nowMs = 6_000L
        )
        val termuxPayload = PersonalLexiconLogic.buildContextPayload(
            snapshot = snap,
            includeAutoLearned = true,
            targetPackage = "com.termux"
        )
        assertTrue(termuxPayload.caption.contains("Terraform"))
        assertTrue(termuxPayload.caption.contains("Proxmox"))

        // 6. Segment isolation strips pre-existing prefix and suffix cleanly
        val isolated = HexAccessibilityService.extractEditedSegment(
            fullEditedText = "Oi pessoal, Vou subir no Supabase hoje. Abraços!",
            prefixBeforeCursor = "Oi pessoal,",
            suffixAfterCursor = "Abraços!"
        )
        assertEquals("Vou subir no Supabase hoje.", isolated)
    }
}
