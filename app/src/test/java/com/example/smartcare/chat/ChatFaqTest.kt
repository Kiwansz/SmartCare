package com.example.smartcare.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** FAQ matching against the 15 questions seeded by supabase/chatbot_module.sql. */
class ChatFaqTest {

    private val questions = listOf(
        "How do I book an appointment? / Macam mana nak buat temujanji?",
        "How do I cancel, and until when? / Macam mana nak batal temujanji, dan sampai bila?",
        "How do I change my appointment time? / Macam mana nak tukar masa temujanji?",
        "How do I check in at the clinic? / Macam mana nak check in di klinik?",
        "What is the check-in code and where do I find it? / Apa itu kod check-in dan di mana saya boleh jumpa?",
        "What should I bring to my appointment? / Apa yang perlu dibawa semasa temujanji?",
        "What are the clinic opening hours? / Klinik buka pukul berapa?",
        "How early should I arrive? / Berapa awal saya patut sampai?",
        "What if I am late? / Kalau saya lambat macam mana?",
        "What happens if I do not come? / Apa jadi kalau saya tidak datang?",
        "How many appointments can I have at once? / Berapa banyak temujanji boleh saya ada?",
        "Can I come without an appointment? / Boleh datang tanpa temujanji?",
        "How do I change my phone number? / Macam mana nak tukar nombor telefon?",
        "I forgot my password. What do I do? / Saya lupa kata laluan. Apa perlu buat?",
        "Can the assistant give medical advice? / Boleh pembantu ini beri nasihat perubatan?",
    )
    private val entries = questions.mapIndexed { i, q -> FaqEntry(i + 1, "C$i", q, "answer ${i + 1}") }

    private fun match(text: String) = ChatEngine.bestFaq(text, entries)?.question?.let { ChatEngine.englishPart(it) }

    @Test fun malayAndShortForms_findTheQuestion() {
        assertEquals("What should I bring to my appointment?", match("apa perlu bawa"))
        assertEquals("What should I bring to my appointment?", match("nak bwk apa"))
        assertEquals("What if I am late?", match("kalau lambat macam mana"))
        assertEquals("What if I am late?", match("what if im late"))
        assertEquals("I forgot my password. What do I do?", match("lupa password"))
        assertEquals("How do I change my phone number?", match("tukar no telefon"))
        assertEquals("How early should I arrive?", match("berapa awal kena sampai"))
        assertEquals("What is the check-in code and where do I find it?", match("mana nak jumpa kod check in"))
        assertEquals("Can I come without an appointment?", match("boleh datang tanpa appt"))
        assertEquals("What should I bring to my appointment?", match("what should i bring"))
    }

    /** "appointment" is in 6 questions; a word only one question has still picks it. */
    @Test fun commonWordsBesideARareWord_stillFindTheQuestion() {
        val late = "What if I am late?"
        for ((text, want) in listOf(
            "Kalau lambat appointment" to late, "kalau lambat temujanji" to late,
            "saya lewat untuk appt" to late, "late for my appointment" to late,
            "lupa password appointment" to "I forgot my password. What do I do?",
        )) {
            assertEquals(text, want, match(text))
            assertEquals(text, want, matchAll(text))
        }
    }

    /** Two rare words from two different questions: the bot can't tell, so it lists them. */
    @Test fun rareWordsFromTwoQuestions_listTheQuestions() {
        assertNull(match("lambat nasihat"))
        assertNull(match("lambat nasihat appointment"))
        assertNull(match("appointment temujanji"))
    }

    @Test fun vagueMessages_listTheQuestionsInstead() {
        assertNull(match("faq"))
        assertNull(match("soalan"))
        assertNull(match("temujanji"))
        assertNull(match(""))
    }

    /** The 15 above plus the 9 from supabase/chatbot_faq_more.sql (questions copied exactly). */
    private val moreQuestions = listOf(
        "What is a follow-up, and why would the clinic call or SMS me? / Apa itu follow-up, bila dan kenapa klinik telefon saya?",
        "I missed a call from the clinic. What now? / Saya terlepas panggilan klinik, macam mana?",
        "How do I get or view my MC (medical certificate)? / Macam mana nak dapat dan tengok MC (sijil cuti sakit)?",
        "Where can I see my medical records and past visits (when was my last visit)? / Mana nak tengok rekod perubatan dan sejarah lawatan saya (bila last datang klinik)?",
        "Where can I see the medicine (prescription) my doctor gave me? / Mana nak tengok ubat (preskripsi) yang doktor bagi?",
        "Why did I not get an appointment reminder? / Kenapa saya tak dapat peringatan (reminder) temujanji?",
        "How do I give feedback or make a complaint? / Macam mana nak bagi maklum balas dan buat aduan?",
        "Can I change my email, address or other details? / Boleh tukar emel, alamat dan maklumat lain?",
        "Can I book for my child or a family member? / Boleh buat tempahan untuk anak dan ahli keluarga?",
    )
    private val allEntries = (questions + moreQuestions).mapIndexed { i, q -> FaqEntry(i + 1, "C$i", q, "answer ${i + 1}") }

    private fun matchAll(text: String) = ChatEngine.bestFaq(text, allEntries)?.question?.let { ChatEngine.englishPart(it) }

    @Test fun moreEntries_findTheirQuestion() {
        val followUp = "What is a follow-up, and why would the clinic call or SMS me?"
        val missed = "I missed a call from the clinic. What now?"
        val mc = "How do I get or view my MC (medical certificate)?"
        val records = "Where can I see my medical records and past visits (when was my last visit)?"
        val medicine = "Where can I see the medicine (prescription) my doctor gave me?"
        val reminder = "Why did I not get an appointment reminder?"
        val feedback = "How do I give feedback or make a complaint?"
        val details = "Can I change my email, address or other details?"
        val family = "Can I book for my child or a family member?"
        for ((text, want) in listOf(
            "Apa itu follow-up?" to followUp, "Bila follow-up saya?" to followUp, "Kenapa klinik nak telefon saya?" to followUp,
            "Saya terlepas panggilan klinik, macam mana?" to missed, "i missed the clinic call" to missed,
            "Macam mana nak dapat MC / sijil cuti sakit?" to mc, "Ada MC saya tak?" to mc, "nak mc" to mc,
            "Boleh tengok atau muat turun MC dalam app?" to mc, "where is my medical certificate" to mc,
            "medical records" to records, "rekod perubatan" to records, "Bila last saya datang klinik?" to records,
            "Mana nak tengok ubat yang doktor bagi?" to medicine, "my prescription" to medicine,
            "Kenapa saya tak dapat reminder appointment?" to reminder, "tak dapat peringatan" to reminder,
            "Macam mana nak bagi maklum balas atau buat aduan?" to feedback, "how to give feedback" to feedback,
            "Macam mana nak tukar email atau alamat?" to details, "tukar emel" to details,
            "Boleh buat appointment untuk anak atau ahli keluarga?" to family, "book for my child" to family,
        )) assertEquals(text, want, matchAll(text))
    }

    @Test fun moreEntries_doNotChangeTheOldMatches() {
        for (text in listOf(
            "apa perlu bawa", "nak bwk apa", "kalau lambat macam mana", "what if im late", "lupa password",
            "tukar no telefon", "berapa awal kena sampai", "mana nak jumpa kod check in", "boleh datang tanpa appt",
            "what should i bring", "klinik buka pukul berapa", "how do i book an appointment", "tukar masa temujanji",
            "boleh beri nasihat perubatan",
        )) assertEquals(text, match(text), matchAll(text))
        for (text in listOf("faq", "soalan", "temujanji", "")) assertNull(text, matchAll(text))
    }

    @Test fun malayRoots() {
        assertEquals("bawa", ChatEngine.root("dibawa"))
        assertEquals("batal", ChatEngine.root("batalkan"))
        assertEquals("tanya", ChatEngine.root("bertanya"))
        assertEquals("dia", ChatEngine.root("dia"))
        assertEquals("terus", ChatEngine.root("terus"))
    }
}
