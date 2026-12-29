package com.alky.aide

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ToolReviewPolicyTest {
    private fun args(path:String)=JSONObject().put("path",path)
    private val defaults=ToolReviewPolicy()

    @Test fun automaticCreationHonorsPathAndLinkedRules(){
        fun rule(path:String,policy:ToolReviewPolicy=defaults)=
            policy.evaluate("create_document",args(path).put("content","report"),access=ExecutionAccess.Auto).effect
        assertEquals(ReviewEffect.Allow,rule("docs/test.pdf"))
        assertEquals(ReviewEffect.Ask,rule(".env/secret.pdf"))
        assertEquals(ReviewEffect.Block,rule("../bad.pdf"))
        assertEquals(ReviewEffect.Ask,rule("ok.pdf",defaults.copy(tools=mapOf("write_file" to ToolRule.Ask))))
        assertEquals(ReviewEffect.Block,rule("ok.pdf",defaults.copy(mode=ReviewMode.ReadOnly)))
    }

    @Test fun automaticApprovalChecksTheWholeCurrentCommand(){
        fun review(command:String)=defaults.evaluate("terminal_command",
            JSONObject().put("command",command),access=ExecutionAccess.Auto)
        for(cmd in listOf("pwd","ls -lah","uname -r","git --version"))
            assertEquals(cmd,ReviewEffect.Allow,review(cmd).effect)
        for(cmd in listOf("pwd; date","pwd\nls","ls | cat","ls > out","ls $(pwd)","bash build.sh","pwd && pwd","./gradlew test")){
            assertEquals(cmd,ReviewEffect.Ask,review(cmd).effect)
            assertFalse(review(cmd).canRemember)
        }
        val query=JSONObject().put("command","pwd")
        assertEquals(ReviewEffect.Allow,defaults.evaluate("terminal_command",query).effect)
        assertEquals(ReviewEffect.Ask,defaults.copy(tools=mapOf("terminal_command" to ToolRule.Ask))
            .evaluate("shell",query,access=ExecutionAccess.Auto).effect)
        assertEquals(ReviewEffect.Ask,defaults.evaluate("exec_command",query.put("cmd","other"),access=ExecutionAccess.Auto).effect)
    }

    @Test fun ordinaryReadsAreSilentUnlessExplicitlyRestricted(){
        for(access in listOf(ExecutionAccess.Restricted,ExecutionAccess.Auto)){
            for(id in listOf("read_file","read_lines","git_diff","search_source","git_review","inspect_asset",inspectApkTool)){
                val input=args(if(id==inspectApkTool)"dist/app.apk" else "docs/file.txt")
                fun check(p:ToolReviewPolicy)=p.evaluate(id,input,access=access).effect
                assertEquals(id,ReviewEffect.Allow,check(defaults))
                assertEquals(id,ReviewEffect.Allow,check(defaults.copy(mode=ReviewMode.ReadOnly)))
                assertEquals(id,ReviewEffect.Ask,check(defaults.copy(mode=ReviewMode.Strict)))
                for(tool in setOf(id,"read_file")){
                    assertEquals(id,ReviewEffect.Ask,check(defaults.copy(tools=mapOf(tool to ToolRule.Ask))))
                    assertEquals(id,ReviewEffect.Block,check(defaults.copy(tools=mapOf(tool to ToolRule.Block))))
                }
            }
            for(path in listOf(".env.local","secret.p12",".aws/config","dir/auth.json","keys/secret.key")){
                assertFalse(defaults.allowsBulkRead(path))
                assertEquals(ReviewEffect.Ask,defaults.evaluate("inspect_asset",args(path),access=access).effect)
            }
            assertEquals(ReviewEffect.Ask,defaults.evaluate("sandbox_frame",JSONObject(),access=access).effect)
            assertEquals(ReviewEffect.Ask,defaults.evaluate("operate_phone",JSONObject(),access=access).effect)
        }
        assertTrue(defaults.allowsBulkRead("app/src/Main.kt"))
        for(path in listOf("/file","../file","x/.git/config","dir\\file"))
            assertFalse(defaults.allowsBulkRead(path))
    }

    @Test fun onlyExactReadQueriesAreSilent(){
        val check=JSONObject().put("operation","check").put("packages","jq")
        assertEquals(ReviewEffect.Allow,defaults.evaluate(termuxPackagesTool,check).effect)
        assertEquals(ReviewEffect.Block,defaults.copy(blockedCommands=listOf("dpkg-query")).evaluate(termuxPackagesTool,check).effect)
        assertEquals(ReviewEffect.Ask,defaults.copy(tools=mapOf("terminal_command" to ToolRule.Ask)).evaluate(termuxPackagesTool,check).effect)
        assertEquals(ReviewEffect.Ask,defaults.evaluate(termuxPackagesTool,check.put("operation","install")).effect)
        val pwd=JSONObject().put("cmd","pwd")
        assertEquals(ReviewEffect.Allow,defaults.evaluate("shell",pwd).effect)
        assertEquals(ReviewEffect.Block,defaults.copy(blockedCommands=listOf("pwd")).evaluate("shell",pwd).effect)
        assertEquals(ReviewEffect.Block,defaults.copy(mode=ReviewMode.ReadOnly).evaluate("shell",pwd).effect)
        assertEquals(ReviewEffect.Ask,defaults.copy(mode=ReviewMode.Strict).evaluate("shell",pwd).effect)
        assertEquals(ReviewEffect.Ask,defaults.evaluate("shell",pwd.put("engine","root")).effect)
    }

    @Test fun fullAccessSkipsPromptsButRequiresRootVerificationAndHonorsBlocks(){
        val full=ExecutionAccess.Full
        val path=args("/")
        assertEquals(ReviewEffect.Block,defaults.evaluate("list_root",path,access=full).effect)
        assertEquals(ReviewEffect.Block,defaults.evaluate("list_root",path,access=ExecutionAccess.Auto,rootVerified=true).effect)
        assertEquals(ReviewEffect.Allow,defaults.evaluate("list_root",path,access=full,rootVerified=true).effect)
        assertEquals(ReviewEffect.Block,defaults.evaluate("list_root",args("/a/.."),access=full,rootVerified=true).effect)
        assertEquals(ReviewEffect.Block,defaults.evaluate("unknown",path,access=full).effect)
        assertEquals(ReviewEffect.Allow,defaults.evaluate("write_file",args("Main.kt"),access=full).effect)
        assertEquals(ReviewEffect.Block,defaults.copy(blockedCommands=listOf("build.sh"))
            .evaluate("terminal_command",JSONObject().put("command","bash build.sh"),access=full).effect)
        assertEquals(ReviewEffect.Block,defaults.copy(tools=mapOf("write_file" to ToolRule.Block))
            .evaluate("write_file",args("Main.kt"),access=full).effect)
        assertEquals(ReviewEffect.Block,defaults.copy(mode=ReviewMode.ReadOnly)
            .evaluate("write_file",args("Main.kt"),access=full).effect)
    }

    @Test fun policyCoversTheWholeCatalogAndFailsClosedForNewTools(){
        (toolGroups.values.flatten()+SkyTool.entries.map {it.wire}+listOf(
            askUserTool,"request_user_input","update_plan","aide_update_plan","checkpoint_goal",
            "create_run_kotlin","terminal_command"
        )).forEach {assertNotNull(it,reviewTool(it))}
        assertEquals(ReviewEffect.Block,defaults.evaluate("not_registered",JSONObject()).effect)
        assertEquals(ReviewEffect.Block,ToolReviewPolicy.decode("bad").evaluate("git_status",JSONObject()).effect)
    }

    @Test fun readingIsScopedToValidPathsWithCredentialChecks(){
        for(tool in listOf("read_file","read_lines","git_diff")){
            assertEquals(ReviewEffect.Allow,defaults.evaluate(tool,args("app/src/Main.kt")).effect)
            for(path in listOf("secrets/.env", ".env.production", "user/LOCAL.properties", "private.p12", "secret.jks", ".ssh/config")){
                assertEquals(path,ReviewEffect.Ask,defaults.evaluate(tool,args(path)).effect)
                assertEquals(path,ReviewEffect.Block,defaults.copy(blockCredentials=true).evaluate(tool,args(path)).effect)
            }
            for(path in listOf("../a","a/../b","a/./d","a\\b","/a","a/.Git/private","a\nb",""))
                assertEquals(path,ReviewEffect.Block,defaults.evaluate(tool,args(path)).effect)
        }
    }

    @Test fun conversationApprovalRequiresAnEligibleToolAndSafeArguments(){
        assertTrue(defaults.evaluate("write_file",args("app/Main.kt")).canRemember)
        assertFalse(defaults.evaluate("write_file",args("app/.env")).canRemember)
        assertFalse(defaults.evaluate("operate_phone",JSONObject()).canRemember)
        assertFalse(defaults.evaluate("skydive_observe",JSONObject()).canRemember)
        assertFalse(defaults.copy(mode=ReviewMode.Strict).evaluate("write_file",args("app/Main.kt")).canRemember)
        val ask=defaults.copy(tools=mapOf("write_file" to ToolRule.Ask))
        assertFalse(ask.evaluate("write_file",args("app/Main.kt")).canRemember)
        assertFalse(ask.evaluate("create_run_kotlin",JSONObject()).canRemember)
    }

    @Test fun explicitRestrictionsAreNeverLoosenedBySwitchingModes(){
        for(mode in ReviewMode.entries){
            val policy=ToolReviewPolicy(mode,mapOf("read_file" to ToolRule.Ask,"git_diff" to ToolRule.Block),
                blockedPaths=listOf("prod/"))
            assertEquals(ReviewEffect.Block,policy.evaluate("read_file",args("Prod/A.kt")).effect)
            assertEquals(ReviewEffect.Ask,policy.evaluate("read_file",args("src/A.kt")).effect)
            assertEquals(ReviewEffect.Block,policy.evaluate("git_diff",args("src/A.kt")).effect)
            assertEquals(ReviewEffect.Ask,policy.evaluate("search_source",JSONObject()).effect)
            assertFalse(policy.allowsBulkRead("PROD/Main.kt"))
            assertEquals(ReviewEffect.Block,policy.evaluate("create_run_kotlin",JSONObject()).effect)
            assertEquals(policy,ToolReviewPolicy.decode(policy.encode()))
        }
    }

    @Test fun stateChangingCallsAlwaysNeedConsentAndReadOnlyRejectsThem(){
        val strict=defaults.copy(mode=ReviewMode.Strict)
        val restricted=defaults.copy(mode=ReviewMode.ReadOnly)
        for(tool in reviewTools.values){
            val args=when(tool.id){
                termuxPackagesTool->JSONObject().put("operation","install").put("packages","jq")
                "transform_media"->args("input.png").put("output","output.jpg")
                else->args("main.kt").put("command","echo hi").put("code","print('hi')")
            }
            assertNotEquals(tool.id,ReviewEffect.Allow,strict.evaluate(tool.id,args).effect)
            if(!tool.readOnly){
                assertEquals(tool.id,ReviewEffect.Ask,defaults.evaluate(tool.id,args).effect)
                assertEquals(tool.id,ReviewEffect.Block,restricted.evaluate(tool.id,args).effect)
            }
        }
        assertEquals(ReviewEffect.Allow,restricted.evaluate("aide_ask_user",JSONObject()).effect)
        assertEquals(ReviewEffect.Allow,restricted.evaluate("aide_update_plan",JSONObject()).effect)
    }

    @Test fun assetsAndPackagesRespectAssociatedRules(){
        val blocked=defaults.copy(blockedPaths=listOf("private"),blockedCommands=listOf("apt-get"))
        val media=args("input.png").put("output","private/new.jpg")
        assertEquals(ReviewEffect.Block,blocked.evaluate("transform_media",media).effect)
        assertEquals(ReviewEffect.Block,blocked.evaluate("transform_media",args("private/in.jpg").put("output","ok.png")).effect)
        assertEquals(ReviewEffect.Block,blocked.evaluate("inspect_apk",args("../foo.apk")).effect)
        val install=JSONObject().put("operation","install").put("packages","jq")
        assertFalse(defaults.evaluate(termuxPackagesTool,install).canRemember)
        assertFalse(defaults.evaluate(termuxPackagesTool,JSONObject().put("operation","check").put("packages","tree")).canRemember)
        assertEquals(ReviewEffect.Block,blocked.evaluate(termuxPackagesTool,install).effect)
        assertEquals(ReviewEffect.Block,defaults.copy(tools=mapOf("terminal_command" to ToolRule.Block)).evaluate(termuxPackagesTool,install).effect)
        assertEquals(ReviewEffect.Block,defaults.evaluate(termuxPackagesTool,install.put("packages","a; echo")).effect)
    }
    @Test fun commandRulesApplyToTheTerminalAndPythonEvenInsideMultilineInput(){
        val policy=defaults.copy(blockedCommands=listOf("git push","upload("))
        for(alias in listOf("terminal_command","shell","exec_command","run_command")){
            assertEquals(ReviewEffect.Block,policy.evaluate(alias,JSONObject().put("command","echo ok\ngit    'push' origin")).effect)
            assertEquals(ReviewEffect.Block,policy.evaluate(alias,JSONObject().put("cmd","Git\tPush")).effect)
            assertEquals(ReviewEffect.Ask,policy.evaluate(alias,JSONObject().put("command","git status")).effect)
            assertEquals(ReviewEffect.Block,policy.evaluate(alias,JSONObject()).effect)
        }
        assertEquals(ReviewEffect.Block,policy.evaluate("run_python",JSONObject().put("code","print(1)\nupload(data)")).effect)
    }

    @Test fun linkedToolsAndProviderAliasesCannotBypassDenyRules(){
        for(id in setOf("git_diff","read_file")){
            val policy=defaults.copy(tools=mapOf(id to ToolRule.Block))
            assertEquals(id,ReviewEffect.Block,policy.evaluate("git_review",JSONObject()).effect)
        }
        assertEquals(ReviewEffect.Allow,defaults.evaluate("git_review",JSONObject()).effect)
        assertEquals(ReviewEffect.Allow,defaults.copy(blockCredentials=true).evaluate("git_review",JSONObject()).effect)
        for(id in kotlinRunTools){
            val policy=defaults.copy(tools=mapOf(id to ToolRule.Block))
            assertEquals(id,ReviewEffect.Block,policy.evaluate("create_run_kotlin",JSONObject()).effect)
        }
        val blocked=defaults.copy(tools=mapOf("ask_user" to ToolRule.Block,"update_plan" to ToolRule.Block,
            "sandbox_swipe" to ToolRule.Block,"gradle_build" to ToolRule.Block))
        for(name in listOf("aide_ask_user","request_user_input","aide_update_plan","skydive_swipe","sandbox_build"))
            assertEquals(name,ReviewEffect.Block,blocked.evaluate(name,JSONObject()).effect)
    }

    @Test fun sessionGrantDoesNotOverrideAnExplicitManualReview(){
        val ask=defaults.copy(tools=mapOf("sandbox_tap" to ToolRule.Ask))
        assertEquals(ReviewEffect.Ask,ask.evaluate("skydive_tap",JSONObject()).effect)
        assertEquals(ReviewEffect.Block,ask.evaluate("skydive_tap",JSONObject(),true).effect)
        val noFrame=defaults.copy(tools=mapOf("sandbox_frame" to ToolRule.Block))
        assertEquals(ReviewEffect.Block,noFrame.evaluate("skydive_tap",JSONObject()).effect)
        assertEquals(ReviewEffect.Ask,noFrame.evaluate("sandbox_tap",JSONObject()).effect)
        val revoked=defaults.copy(tools=mapOf("operate_phone" to ToolRule.Block))
        for(action in SkyTool.entries)assertEquals(ReviewEffect.Block,revoked.evaluate(action.wire,JSONObject(),true).effect)
        assertEquals(ReviewEffect.Block,defaults.copy(mode=ReviewMode.Strict).evaluate("operate_phone",JSONObject()).effect)
    }

    @Test fun theAuditIsBoundedAndDoesNotPersistArbitraryNamesOrArguments(){
        var raw=""
        repeat(ReviewEntry.limit+3){raw=ReviewEntry.prepend(raw,"write_file",ReviewOutcome.Approved)}
        raw=ReviewEntry.prepend(raw,"private_abcdef",ReviewOutcome.Blocked)
        assertFalse(raw.contains("private_abcdef"))
        val entries=ReviewEntry.entries(raw)
        assertEquals(ReviewEntry.limit,entries.size)
        assertEquals("unknown",entries.first().id)
        assertEquals(ReviewOutcome.Blocked,entries.first().outcome)
        assertTrue(entries.drop(1).all {it.id=="write_file"})
    }

    @Test fun approvalPreviewShowsControlCharactersAndFileChangesWithoutDuplicatingTheBody(){
        val preview=reviewPreview(args("write\u202e.kt").put("content","original-body").put("token","secret"),"− old\n+ new")
        assertFalse(preview.contains("secret"))
        assertFalse(preview.contains("original-body"))
        assertTrue(preview.contains("\\u202e"))
        assertTrue(preview.contains("+ new"))
    }
}
