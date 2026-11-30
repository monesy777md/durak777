package com.durak.assistant

enum class Suit(val symbol: String, val isRed: Boolean, val key: String) {
    HEARTS("♥", true, "hearts"),
    DIAMONDS("♦", true, "diamonds"),
    CLUBS("♣", false, "clubs"),
    SPADES("♠", false, "spades")
}

enum class Rank(val value: Int, val label: String) {
    SIX(6, "6"),
    SEVEN(7, "7"),
    EIGHT(8, "8"),
    NINE(9, "9"),
    TEN(10, "10"),
    JACK(11, "J"),
    QUEEN(12, "Q"),
    KING(13, "K"),
    ACE(14, "A");

    companion object {
        fun fromValue(v: Int): Rank? = entries.find { it.value == v }
    }
}

data class Card(val rank: Rank, val suit: Suit) : Comparable<Card> {
    val label: String get() = "${rank.label}${suit.symbol}"
    val assetKey: String get() = "${rank.value}_${suit.key}"

    fun beats(other: Card, trump: Suit): Boolean {
        if (this.suit == other.suit) return this.rank.value > other.rank.value
        return this.suit == trump && other.suit != trump
    }

    override fun compareTo(other: Card): Int {
        val s = suit.ordinal.compareTo(other.suit.ordinal)
        return if (s != 0) s else rank.value.compareTo(other.rank.value)
    }

    override fun toString(): String = label

    companion object {
        val FULL_36_DECK: Set<Card> by lazy {
            Suit.entries.flatMap { s -> Rank.entries.map { r -> Card(r, s) } }.toSet()
        }
    }
}

data class TablePair(
    val attack: Card,
    val defense: Card? = null
)

data class RoiRect(
    val leftPct: Float,
    val topPct: Float,
    val rightPct: Float,
    val bottomPct: Float
)

sealed class Move {
    data class Attack(val card: Card) : Move() {
        override fun toString(): String = "Atacă cu ${card.label}"
    }
    data class ThrowIn(val card: Card) : Move() {
        override fun toString(): String = "Aruncă ${card.label}"
    }
    data class Defend(val target: Card, val withCard: Card) : Move() {
        override fun toString(): String = "Bate ${target.label} cu ${withCard.label}"
    }
    data object PassBita : Move() {
        override fun toString(): String = "Bita (Treci)"
    }
    data object Take : Move() {
        override fun toString(): String = "Ia cărțile"
    }
}

data class SolverRecommendation(
    val bestMove: Move?,
    val winProbability: Float,
    val isExactEndgame: Boolean
)
