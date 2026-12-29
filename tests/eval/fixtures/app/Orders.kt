package app

import data.deliveryCost
import data.nextPage
import data.safeLabel

fun payable(cents: Int) = cents + deliveryCost(cents)

fun cursorFor(offset: Int, size: Int) = nextPage(offset, size)

fun labelFor(name: String) = safeLabel(name)
