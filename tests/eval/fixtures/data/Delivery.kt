package data

const val FREE_LIMIT = 500

fun deliveryCost(cents: Int): Int = if (cents > FREE_LIMIT) 0 else 20

fun nextPage(offset: Int, size: Int): Int = offset + 1

fun safeLabel(name: String): String = name.trim()
