package dev.luke.assistant

internal fun directEvidenceChecks(verify: (Boolean) -> Unit) {
    val evidence = RouteEvidence.bundled
    val prior = RouteEvidence.parse("""{"version":1,"split":"dev","suite":"external","profiles":[]}""")
    val data = requireNotNull(RouteEvidence::class.java.getResourceAsStream("/routing-direct-v1.json")).use { it.readBytes() }
    verify(prior.withDirect(data + 0.toByte()) === prior && prior.withDirect(data) !== prior)
    val kinds = listOf("qa", "retrieval", "fix", "refactor", "style", "recovery")
    val expected = listOf(
        Triple("gpt-5.4-mini", Effort.LOW, listOf(166, 48, 280)),
        Triple("gpt-5.3-codex", Effort.MEDIUM, listOf(177, 58, 295)),
        Triple("deepseek-flash", Effort.LOW, listOf(199, 57, 305)),
        Triple("deepseek-v4-pro", Effort.HIGH, listOf(209, 65, 317))
    )
    for ((id, level, totals) in expected) {
        val backend = if (id.startsWith("gpt-")) Backend.COMPATIBLE else Backend.DEEPSEEK
        val e = Endpoint(backend, backend.base, id, "test", level)
        val info = ModelInfo(id)
        val auto = e.copy(effort = Effort.DEFAULT)
        val rows = kinds.map { kind ->
            val row = evidence.scores(e, info, kind).single()
            verify(row.effort == level && row.trials == 3 && row.usages.size in 36..216)
            verify(evidence.scores(auto, info, kind).single() == row)
            verify(evidence.scores(e.copy(effort = Effort.NONE), info, kind).isEmpty())
            verify(evidence.scores(e.copy(effort = Effort.MAX), info, kind).isEmpty())
            verify(evidence.scores(auto, info.copy(effortLevels = listOf(Effort.NONE)), kind).isEmpty())
            verify(evidence.scores(auto.copy(model = "another-model"), info, kind).isEmpty())
            verify(evidence.scores(e.copy(backend = Backend.OPENROUTER, address = Backend.OPENROUTER.base), info, kind).isEmpty())
            if (e.officialOpenAI) verify(evidence.scores(e.copy(address = "https://example.invalid/v1"), info, kind).isEmpty())
            row
        }
        verify(rows.sumOf { it.successes } == totals[0] && rows.sumOf { it.usages.size } == totals[2])
        verify(evidence.stableTasks(e) == totals[1] && evidence.stableTasks(auto) == null)
        val row = rows.first { it.successes > 0 }
        val target = RouteTarget(e, info, 8192, null)
        verify(row.cost(target, 0L) != null)
        verify(row.cost(target.copy(rates = TokenRates(1.toBigDecimal(), 2.toBigDecimal(),
            1.toBigDecimal(), 3.toBigDecimal())), 0L) == null)
        verify(row.cost(target.copy(model = info.copy(tariff = Tariff("USD", "unknown") { _, _ -> null })), 0L) == null)
    }
}
