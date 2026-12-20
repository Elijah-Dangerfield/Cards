package com.dangerfield.cards.libraries.gameplay

/** Public matchmaking and funded rebuys share the same wallet minimum. */
object EntryBar {
    /** Wallet must cover ≥ this many buy-ins to enter (or rebuy at) a tier — the 25% rule. */
    const val MIN_BALANCE_BUYIN_MULTIPLE = 4L

    /** Whether [balance] clears the entry bar for a table at [buyIn]. */
    fun canSit(balance: Long, buyIn: Long): Boolean = balance >= buyIn * MIN_BALANCE_BUYIN_MULTIPLE

    /** The smallest balance that clears the entry bar for a table at [buyIn]. */
    fun minBalanceToSit(buyIn: Long): Long = buyIn * MIN_BALANCE_BUYIN_MULTIPLE

    /** The largest buy-in [balance] can clear the entry bar for. */
    fun maxAffordableBuyIn(balance: Long): Long = balance / MIN_BALANCE_BUYIN_MULTIPLE
}
