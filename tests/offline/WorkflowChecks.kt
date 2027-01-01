package dev.luke.assistant

internal fun workflowChecks(verify: (Boolean) -> Unit) {
    fun command(json: String) = ModelCommand.parse(checkNotNull(actionObject(json, true)))
    val valid = """{"command":{"purpose":"运行单元测试","program":"python3","args":["-m","unittest","discover"],"cwd":"app"}}"""
    verify(command(valid).command.display() == "python3 -m unittest discover")
    val invalid = listOf(
        valid.replace("\"app\"", "\"../app\""), valid.replace("python3", "/bin/sh"),
        valid.replace("\"args\":", "\"unknown\":1,\"args\":"),
        valid.replace("\"-m\"", "false"), valid.replace("\"-m\"", "\";\""),
        valid.replace("运行单元测试", ""), valid.replace("运行单元测试", "OK\\nrun something else"),
        valid.replace("\"command\"", "\"tools\":[],\"command\""),
        valid.replace("\"command\"", "\"edits\":[],\"command\""),
        valid.replace("\"args\":", "\"args\":[],\"args\":"),
        "这里举例 $valid", "```json\n$valid\n```"
    )
    for (raw in invalid) verify(runCatching { command(raw) }.isFailure)
    fun change(path: String, text: String, op: Operation = Operation.MODIFY) =
        FileChange(null, path, listOf(Part(0, 0, text)), op)
    val small = Proposal(listOf(change("app/tips.py", "Try again.")))
    val login = Proposal(listOf(change("app/auth.py", "checkRole(user)")))
    val tests = change("tests/test_auth.py", "assert validate('x') == False", Operation.CREATE)
    val work = Proposal(login.files + tests)
    fun smart(p: Proposal?, risk: Risk = Risk.MEDIUM) = editPlan("修改提示", risk, VerifyMode.SMART, p)
    verify(smart(small).mode == VerifyMode.AFTER)
    verify(smart(login).mode == VerifyMode.BEFORE && smart(work).review)
    verify(smart(null, Risk.HIGH).review && smart(null, Risk.HIGH).mode == VerifyMode.BEFORE)
    verify(editPlan("增加邮箱校验并补充单元测试", Risk.MEDIUM, VerifyMode.SMART).review)
    verify(editPlan("重构", Risk.HIGH, VerifyMode.AFTER).mode == VerifyMode.AFTER)
    verify(editPlan("改文案", Risk.LOW, VerifyMode.BEFORE).mode == VerifyMode.BEFORE)
    verify(smart(Proposal(listOf(change("a.py", "", Operation.DELETE)))).review)
    val repaired = Proposal(listOf(change("app/auth.py", "checkPermissions(user)"), tests))
    val guard = RepairScope(work)
    verify(guard.accepts(repaired))
    verify(!guard.accepts(Proposal(listOf(change("app/auth.py", "test"), change(tests.path, "pass", Operation.CREATE)))))
    verify(!guard.accepts(Proposal(listOf(change("app/auth.py", "test")))))
    verify(!guard.accepts(Proposal(repaired.files + change("other.py", "extra"))))
    verify(!guard.accepts(Proposal(listOf(change("app/auth.py", "", Operation.DELETE), tests))))
    verify(!guard.accepts(work))
    for (path in listOf("app/FooTests.kt", "src/androidTest/kotlin/Fix.kt", "app/UserSpec.kt",
        "commonTest/Users.kt", "scripts/validate_test.py", "example/loader.spec.ts")) {
        verify(!RepairScope(Proposal(listOf(change(path, "x")))).possible)
    }
    verify(!smart(Proposal(listOf(change("app/AuthorLabel.kt", "updated author label")))).review)
    verify(smart(Proposal(listOf(change("app/Access.kt", "fun verifyPermission() = true")))).review)
    verify(smart(Proposal(listOf(change("app/Account.kt", "fun authenticate() = true")))).review)
    val after = RepairScope.afterReview(work)
    verify(!after.accepts(repaired))
    login.files.first().parts.single().decision = Decision.ACCEPTED
    tests.parts.single().decision = Decision.REJECTED
    val accepted = RepairScope.afterReview(work)
    verify(accepted.accepts(Proposal(listOf(change("app/auth.py", "better")))))
    verify(!accepted.accepts(repaired))
    verify(!accepted.accepts(Proposal(listOf(change("new.py", "surprise")))))
    verify(!accepted.accepts(Proposal(listOf(change("app/auth.py", "", Operation.DELETE)))))
}
