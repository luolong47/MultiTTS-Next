package com.multitts.next.ui

import com.multitts.next.ui.screens.DeckCollapseState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeckCollapseStateTest {
    private val scope = CoroutineScope(Job().apply { cancel() })

    @Test
    fun upwardListScrollDoesNotCollapseDeck() {
        val deck = DeckCollapseState(false, scope)
        assertEquals(0f, deck.dragAtListEdge(-100f, 100f), 0f)
        deck.finish(-800f, 400f) { error("List scroll changed the deck") }
        assertFalse(deck.collapsed)
    }

    @Test
    fun handleCollapsesAndPullingDownAtListTopExpands() {
        val deck = DeckCollapseState(false, scope)
        deck.dragHandle(-70f, 100f)
        deck.finish(0f, 400f) { assertTrue(it) }
        assertTrue(deck.collapsed)
        assertEquals(70f, deck.dragAtListEdge(90f, 100f), 0.001f)
        deck.finish(0f, 400f) { assertFalse(it) }
        assertFalse(deck.collapsed)
    }

    @Test
    fun cancelledHandleDragKeepsLastCommittedState() {
        val deck = DeckCollapseState(true, scope)
        deck.dragHandle(100f, 100f)
        deck.cancel()
        deck.finish(900f, 400f) { error("Cancelled drag changed the deck") }
        assertTrue(deck.collapsed)
    }
}
