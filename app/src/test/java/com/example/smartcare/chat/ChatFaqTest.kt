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

    @Test fun vagueMessages_listTheQuestionsInstead() {
        assertNull(match("faq"))
        assertNull(match("soalan"))
        assertNull(match("temujanji"))
        assertNull(match(""))
    }

    @Test fun malayRoots() {
        assertEquals("bawa", ChatEngine.root("dibawa"))
        assertEquals("batal", ChatEngine.root("batalkan"))
        assertEquals("tanya", ChatEngine.root("bertanya"))
        assertEquals("dia", ChatEngine.root("dia"))
        assertEquals("terus", ChatEngine.root("terus"))
    }
}
