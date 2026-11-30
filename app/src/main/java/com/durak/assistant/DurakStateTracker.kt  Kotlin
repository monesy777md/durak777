package com.durak.assistant

class DurakStateTracker {

    var trumpCard: Card? = null
        private set

    val trumpSuit: Suit
        get() = trumpCard?.suit ?: Suit.SPADES

    var myHand: List<Card> = emptyList()
        private set

    var tableCards: List<Card> = emptyList()
        private set

    val discardedCards = mutableSetOf<Card>()
    val knownOpponentCards = mutableSetOf<Card>()

    private var previousTableCards: List<Card> = emptyList()
    private var previousMyHandSize: Int = 0
    private var lastRoundTableSnapshot: List<Card> = emptyList()
    private var lastRoundOpponentTook: Boolean = false

    val unknownPool: Set<Card>
        get() {
            val known = mutableSetOf<Card>()
            trumpCard?.let { known.add(it) }
            known.addAll(myHand)
            known.addAll(tableCards)
            known.addAll(discardedCards)
            known.addAll(knownOpponentCards)
            return Card.FULL_36_DECK - known
        }

    fun reset() {
        trumpCard = null
        myHand = emptyList()
        tableCards = emptyList()
        discardedCards.clear()
        knownOpponentCards.clear()
        previousTableCards = emptyList()
        previousMyHandSize = 0
        lastRoundTableSnapshot = emptyList()
        lastRoundOpponentTook = false
    }

    fun updateFromVision(
        detectedTrump: Card?,
        detectedHand: List<Card>,
        detectedTable: List<Card>
    ): Boolean {
        val before = "$trumpCard|$myHand|$tableCards"
        if (detectedTrump != null && trumpCard == null) {
            trumpCard = detectedTrump
        }

        for (c in detectedTable) {
            knownOpponentCards.remove(c)
        }

        if (previousTableCards.isNotEmpty() && detectedTable.isEmpty()) {
            lastRoundTableSnapshot = previousTableCards.toList()
            val myHandGrewWithTableCards = detectedHand.any { it in previousTableCards }
            if (myHandGrewWithTableCards) {
                lastRoundOpponentTook = false
            } else {
                discardedCards.addAll(previousTableCards)
                lastRoundOpponentTook = false
            }
        }

        myHand = detectedHand
        tableCards = detectedTable
        previousTableCards = detectedTable
        previousMyHandSize = detectedHand.size

        val after = "$trumpCard|$myHand|$tableCards"
        return before != after
    }

    fun toggleLastTransitionResult() {
        if (lastRoundTableSnapshot.isEmpty()) return
        if (!lastRoundOpponentTook) {
            discardedCards.removeAll(lastRoundTableSnapshot.toSet())
            knownOpponentCards.addAll(lastRoundTableSnapshot)
            lastRoundOpponentTook = true
        } else {
            knownOpponentCards.removeAll(lastRoundTableSnapshot.toSet())
            discardedCards.addAll(lastRoundTableSnapshot)
            lastRoundOpponentTook = false
        }
    }
}
