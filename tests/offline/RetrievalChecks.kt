package dev.luke.assistant

internal fun retrievalChecks(verify: (Boolean) -> Unit) {
    val kotlin = LocalRanking("app/detail/Profile.kt", "package feature.detail\nimport customers.UserStore", "UserStore")
    val imported = kotlin.score("data/customers/UserStore.kt", "package customers\nclass UserStore")
    val prefix = kotlin.score("data/customers/v2/UserStore.kt", "package customers.v2\nclass UserStore")
    val neighbor = kotlin.score("app/detail/Used.kt", "package feature.detail\nval store = UserStore()")
    val other = kotlin.score("app/search/Used.kt", "package feature.search\nval store = UserStore()")
    verify(imported > prefix && neighbor > other)
    verify(kotlin.pathScore("data/customers/UserStore.kt") > kotlin.pathScore("old/customers/v2/UserStore.kt"))
    val java = LocalRanking("src/cart/Cart.java", "package cart;\nimport static billing.Total.sum;", "sum")
    verify(java.score("lib/billing/Total.java", "package billing;\nclass Total {}") >
        java.score("lib/old/Total.java", "package old;\nclass Total {}"))
    val python = LocalRanking("app/report.py", "from shipping.rates import total as cost", "total")
    verify(python.score("src/shipping/rates.py", "def total(): pass") >
        python.score("src/store/rates.py", "def total(): pass"))
    verify(python.score("app/invoice.py", "from shipping.rates import total\namount = total()") >
        python.score("app/old.py", "from shipping.rates import total"))
    val hidden = LocalRanking("app/report.py", "# from shipping.rates import total", "total")
    verify(hidden.score("src/shipping/rates.py", "def total(): pass") ==
        hidden.score("src/store/rates.py", "def total(): pass"))
    verify(typedParameters("替换 loadUser(id: Long) 的签名", "loadUser") == "id:Long")
    verify(typedParameters("loadUser(id: Long) or loadUser(name: String)", "loadUser") == null)
    verify(typedParameters("loadUser() 和 loadUser(7)", "loadUser") == null)
}
