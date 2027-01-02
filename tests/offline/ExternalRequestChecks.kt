package dev.luke.assistant

internal fun externalRequestChecks(verify: (Boolean) -> Unit) {
    val body = """"external_tool":{"name":"lookup","arguments":{"ticket":12}}"""
    verify(actionObject("{$body}", true)?.has("external_tool") == true)
    for (extra in listOf(""""edits":[]""", """"command":{}""", """"tools":[]""", """"external_tool":{}""")) {
        verify(actionObject("{$body,$extra}", true) == null)
        verify(actionObject("```json\n{$body,$extra}\n```", true) == null)
    }
    verify(actionObject("{$body}", false)?.has("external_tool") == true)
    verify(actionObject("```\n{$body}\n```", true) == null)
}
