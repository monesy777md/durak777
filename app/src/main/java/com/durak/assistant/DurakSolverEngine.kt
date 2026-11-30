package com.durak.assistant

import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

class DurakSolverEngine {

    fun solveBestMove(tracker: DurakStateTracker): SolverRecommendation {
        val hand = tracker.myHand
        if (hand.isEmpty()) {
            return SolverRecommendation(null, 50f, false)
        }

        val trump = tracker.trumpSuit
        val table = tracker.tableCards
        val legalMoves = generateLegalMoves(hand, table, trump)

        if (legalMoves.isEmpty()) {
            return SolverRecommendation(null, 50f, false)
        }
        if (legalMoves.size == 1) {
            return SolverRecommendation(legalMoves.first(), 60f, tracker.unknownPool.isEmpty())
        }

        val unknown = tracker.unknownPool.toList()
        val isEndgame = unknown.size <= 6

        val simulations = if (isEndgame) 40 else 60
        var bestMove = legalMoves.first()
        var bestScore = Double.NEGATIVE_INFINITY

        for (move in legalMoves) {
            var totalScore = 0.0
            repeat(simulations) {
                val sampledOppHand = sampleOpponentHand(
                    knownOpp = tracker.knownOpponentCards,
                    unknownPool = unknown,
                    targetSize = max(1, min(6, tracker.knownOpponentCards.size + unknown.size / 2))
                )
                totalScore += evaluateMoveHeuristicAndRollout(
                    move = move,
                    myHand = hand,
                    oppHand = sampledOppHand,
                    table = table,
                    trump = trump,
                    deckRemaining = max(0, unknown.size - sampledOppHand.size)
                )
            }
            val avg = totalScore / simulations
            if (avg > bestScore) {
                bestScore = avg
                bestMove = move
            }
        }

        val winPct = ((bestScore + 100.0) / 200.0 * 100.0).toFloat().coerceIn(5f, 99f)
        return SolverRecommendation(bestMove, winPct, isEndgame)
    }

    private fun generateLegalMoves(hand: List<Card>, table: List<Card>, trump: Suit): List<Move> {
        if (table.isEmpty()) {
            return hand.map { Move.Attack(it) }
        }

        return if (table.size % 2 == 1) {
            val undefended = table.last()
            val beatingCards = hand.filter { it.beats(undefended, trump) }
            val moves = beatingCards.map { Move.Defend(undefended, it) }.toMutableList<Move>()
            moves.add(Move.Take)
            moves
        } else {
            val ranksOnTable = table.map { it.rank }.toSet()
            val throwIns = hand.filter { it.rank in ranksOnTable }.map { Move.ThrowIn(it) }
            throwIns + Move.PassBita
        }
    }

    private fun sampleOpponentHand(
        knownOpp: Set<Card>,
        unknownPool: List<Card>,
        targetSize: Int
    ): List<Card> {
        val result = knownOpp.toMutableList()
        val need = (targetSize - result.size).coerceAtLeast(0)
        if (need > 0 && unknownPool.isNotEmpty()) {
            result.addAll(unknownPool.shuffled(Random).take(need))
        }
        return result
    }

    private fun evaluateMoveHeuristicAndRollout(
        move: Move,
        myHand: List<Card>,
        oppHand: List<Card>,
        table: List<Card>,
        trump: Suit,
        deckRemaining: Int
    ): Double {
        fun cardStrength(c: Card): Double {
            val base = c.rank.value.toDouble()
            return if (c.suit == trump) base + 14.0 else base
        }

        return when (move) {
            is Move.Attack -> {
                val c = move.card
                val sameRankCount = myHand.count { it.rank == c.rank }
                var score = 35.0 - cardStrength(c) * 1.4 + (sameRankCount - 1) * 8.0
                if (deckRemaining == 0 && myHand.size <= 3) {
                    val canOppBeat = oppHand.any { it.beats(c, trump) }
                    if (!canOppBeat) score += 45.0
                }
                score
            }
            is Move.ThrowIn -> {
                val c = move.card
                val penalty = if (c.suit == trump && deckRemaining > 0) 24.0 else 0.0
                30.0 - cardStrength(c) * 1.2 - penalty
            }
            is Move.Defend -> {
                val c = move.withCard
                val trumpPenalty = if (c.suit == trump && deckRemaining > 2) 16.0 else 0.0
                40.0 - cardStrength(c) * 1.3 - trumpPenalty
            }
            is Move.PassBita -> 12.0
            is Move.Take -> -25.0
        }
    }
}
