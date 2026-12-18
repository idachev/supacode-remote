package com.idachev.supacoderemote.protocol

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Примерите са от docs/remote-access-protocol.md в repo-то на Supacode, дума по дума. */
class ProtocolCodecTest {

  /** Кадър от Mac-а и прочетеното от него; `null` — кадърът се пропуска. */
  private fun assertDecodes(vararg cases: Pair<String, ServerMessage?>) =
    cases.forEach { (text, expected) -> assertEquals(text, expected, ProtocolCodec.decode(text)) }

  /** Заявка към Mac-а и точно този JSON за нея. */
  private fun assertEncodes(vararg cases: Pair<ClientMessage, String>) = cases.forEach { (message, expected) ->
    assertEquals(Json.parseToJsonElement(expected), Json.parseToJsonElement(ProtocolCodec.encode(message)))
  }

  private fun decodeList(text: String) = ProtocolCodec.decode(text) as ListReply

  // ---- relay и hello ----

  @Test
  fun `relay казва дали Mac-ът е онлайн, а от нов relay — и кои Mac-ове има`() = assertDecodes(
    // Без hosts е стар relay, а празен списък е нов relay без Mac-ове.
    """{"t":"relay","hostOnline":true}""" to RelayStatus(true, host = null, hosts = null),
    """{"t":"relay","hostOnline":false}""" to RelayStatus(false, host = null, hosts = null),
    """{"t":"relay","hostOnline":false,"hosts":[]}""" to RelayStatus(false, host = null, hosts = emptyList()),
    // Mac без name и без online е без име и извън линия.
    """{"t":"relay","hostOnline":true,"host":"3f9a0c1d2e4b5a69",
      "hosts":[{"id":"3f9a0c1d2e4b5a69","name":"Office Mac","online":true},{"id":"default"},{"id":"x","online":false}]}""" to
      RelayStatus(
        hostOnline = true,
        host = "3f9a0c1d2e4b5a69",
        hosts = listOf(HostInfo("3f9a0c1d2e4b5a69", "Office Mac", true), HostInfo("default", null, false), HostInfo("x", null, false)),
      ),
  )

  @Test
  fun `hello носи името на Mac-а, а hostId, app и caps — само от нов host`() = assertDecodes(
    """{"t":"hello","v":1,"host":"Mac mini"}""" to HelloReply(1, "Mac mini", hostId = null, app = null, caps = emptyList()),
    """{"t":"hello","v":1,"host":"Mac","hostId":"3f9a0c1d2e4b5a69"}""" to HelloReply(1, "Mac", hostId = "3f9a0c1d2e4b5a69"),
    """{"t":"hello","v":1,"host":"Mac","app":"Supacode 0.11.5 (154)"}""" to HelloReply(1, "Mac", app = "Supacode 0.11.5 (154)"),
    """{"t":"hello","v":1,"host":"Mac","caps":["attach.keep","watch","layout","tab.close","pane.split","pane.close","resize.hold"]}""" to
      HelloReply(1, "Mac", caps = listOf("attach.keep", "watch", "layout", "tab.close", "pane.split", "pane.close", "resize.hold")),
    """{"t":"hello","v":1,"caps":"watch"}""" to null,
  )

  // ---- list ----

  @Test
  fun `list от примера се чете цял`() {
    // Примерът от документа, с буквалните „main|pinned|unpinned“ и „busy|awaitingInput|…“.
    val text = """
      {"t":"list","id":1,"repos":[
        {"id":"<repository id>","name":"supacode","group":"<sidebar group name, omitted when none>","worktrees":[
          {"id":"<worktree id>","name":"remote-access","branch":"remote-access",
           "status":"main|pinned|unpinned","focused":true,"title":"<custom title or null>",
           "working":true,"tabs":[
             {"id":"<tab uuid>","contentId":"<content uuid>","title":"claude","focused":true,
              "working":false,"readOnly":false,
              "agents":[{"agent":"claude","activity":"busy|awaitingInput|idle|error|compacting"}]}
           ]}
        ]}
      ]}
    """.trimIndent()
    val reply = decodeList(text)
    assertEquals(1, reply.id)
    val repo = reply.repos.single()
    assertEquals("supacode", repo.name)
    assertEquals("<sidebar group name, omitted when none>", repo.group)
    val wt = repo.worktrees.single()
    assertEquals("remote-access", wt.name)
    assertEquals("remote-access", wt.branch)
    assertTrue(wt.focused)
    assertTrue(wt.working)
    assertEquals("<custom title or null>", wt.displayName)
    // Непознат статус не чупи четенето и отива при активните.
    assertEquals(WorktreeStatus.UNPINNED, WorktreeStatus.of(wt.status))
    val tab = wt.tabs.single()
    assertEquals("<content uuid>", tab.contentId)
    assertEquals("claude", tab.title)
    assertFalse(tab.readOnly)
    assertEquals(AgentBadge("claude", "busy|awaitingInput|idle|error|compacting"), tab.agents.single())
    assertEquals(AgentActivity.UNKNOWN, AgentActivity.of(tab.agents.single().activity))
  }

  @Test
  fun `изпуснатите и null полета на list са със стойност по подразбиране — стар host`() {
    val reply = decodeList(
      """{"t":"list","id":8,"repos":[{"id":"r","name":"n","worktrees":[
        {"id":"w","name":"feature","branch":"feature","status":"pinned","focused":false,"title":null,"working":false,
         "tabs":[{"id":"t","contentId":"c","title":"zsh","focused":false,"working":true,"readOnly":true,
                  "agents":[{"agent":"codex","activity":"awaitingInput"}]}]},
        {"id":"w2","name":"x","branch":"x","status":"unpinned","focused":false,"working":false,"tabs":[]}]}]}""",
    )
    assertFalse(reply.canRefreshWorktrees)
    assertEquals(emptyList<LoadFailure>(), reply.loadFailures)
    assertEquals(emptyList<SidebarSection>(), reply.sections)
    val repo = reply.repos.single()
    assertNull(repo.group)
    assertNull(repo.rowIds)
    assertFalse(repo.canCreateWorktree)
    val (wt, other) = repo.worktrees
    assertNull("title null", wt.title)
    assertNull("без title", other.title)
    assertEquals("feature", wt.displayName)
    assertFalse(wt.canDeleteWorktree)
    assertEquals(WorktreeStatus.PINNED, WorktreeStatus.of(wt.status))
    val tab = wt.tabs.single()
    assertTrue(tab.readOnly)
    assertNull(tab.busy)
    assertEquals(AgentActivity.AWAITING_INPUT, AgentActivity.of(tab.agents.single().activity))
  }

  @Test
  fun `активностите от протокола`() = listOf(
    "busy" to AgentActivity.BUSY,
    "awaitingInput" to AgentActivity.AWAITING_INPUT,
    "idle" to AgentActivity.IDLE,
    "error" to AgentActivity.ERROR,
    "compacting" to AgentActivity.COMPACTING,
  ).forEach { (wire, activity) -> assertEquals(activity, AgentActivity.of(wire)) }

  @Test
  fun `list носи sections, rowIds, loadFailures и правата, а непознатите полета не пречат`() {
    val reply = decodeList(
      """{"t":"list","id":1,"canRefreshWorktrees":true,
      "loadFailures":[{"repositoryId":"/r/b","message":"not a git repository"}],
      "repos":[
      {"id":"r1","name":"supacode","canCreateWorktree":true,"rowIds":["w1"],"worktrees":[
        {"id":"w1","name":"main","status":"main","tabs":[]},{"id":"w2","name":"x","canDeleteWorktree":true}]},
      {"id":"r2","name":"n"}],
      "sections":[
        {"kind":"active","title":"Active","worktreeIds":["<worktree id>", "…"]},
        {"kind":"pinned","title":"Pinned","worktreeIds":["…"]},
        {"kind":"group","title":"Work","collapsed":true,"repositoryIds":["<repository id>"]},
        {"kind":"repository","repositoryId":"<repository id>","extra":1}
      ]}""",
    )
    assertTrue(reply.canRefreshWorktrees)
    assertEquals(listOf(LoadFailure("/r/b", "not a git repository")), reply.loadFailures)
    assertEquals(listOf(true, false), reply.repos.map { it.canCreateWorktree })
    val repo = reply.repos.first()
    assertEquals(listOf("w1"), repo.rowIds)
    assertEquals(listOf(false, true), repo.worktrees.map { it.canDeleteWorktree })
    assertEquals(
      listOf(
        SidebarSection(kind = "active", title = "Active", worktreeIds = listOf("<worktree id>", "…")),
        SidebarSection(kind = "pinned", title = "Pinned", worktreeIds = listOf("…")),
        SidebarSection(kind = "group", title = "Work", collapsed = true, repositoryIds = listOf("<repository id>")),
        SidebarSection(kind = "repository", repositoryId = "<repository id>"),
      ),
      reply.sections,
    )
  }

  @Test
  fun `зает таб - busy от Mac-а, а при стар host working или агент`() {
    assertTrue(Tab("t", "c", busy = true).isBusy)
    assertFalse(Tab("t", "c", busy = false, working = true).isBusy)
    assertFalse(Tab("t", "c").isBusy)
    assertTrue(Tab("t", "c", working = true).isBusy)
    assertTrue(Tab("t", "c", agents = listOf(AgentBadge("claude", "idle"))).isBusy)
  }

  /**
   * Отдалеченият клиент в Supacode (branch `remote-client-host`) добави `layout` и нови съобщения.
   * Телефонът не ги ползва, но те не бива да чупят нищо.
   */
  @Test
  fun `layout и съобщенията за pane-ове не чупят decoder-а`() {
    val list = decodeList(
      """
      {"t":"list","id":null,"repos":[{"id":"r","name":"n","worktrees":[{"id":"w","name":"main","tabs":[
        {"id":"t1","contentId":"c1","title":"zsh"},{"id":"t2","contentId":"c2","title":"claude"}],
        "layout":{"mode":"tabsPerSplit","activeGroupId":"main","groups":[{"id":"main","focusedPaneId":"p2",
          "tree":{"split":{"direction":"horizontal","ratio":0.5,"left":{"pane":"p1"},"right":{"pane":"p2"}}}}],
          "panes":[{"id":"p1","tabIds":["t1"],"selectedTabId":"t1"},{"id":"p2","tabIds":["t2"]}]}}]}]}
      """.trimIndent(),
    )
    assertEquals(listOf("c1", "c2"), list.repos.single().worktrees.single().tabs.map { it.contentId })
    assertDecodes(
      """{"t":"pane.split","id":7,"worktreeId":"w","paneId":"p","tabId":"t","contentId":"c"}""" to null,
      """{"t":"pane.close","id":8,"paneId":"p","worktreeId":"w"}""" to null,
    )
  }

  // ---- другите отговори ----

  @Test
  fun `отговорите на Mac-а се четат точно като в протокола`() = assertDecodes(
    """{"t":"attached","id":2,"contentId":"c1","cols":180,"rows":50}""" to Attached(2, "c1", 180, 50),
    """{"t":"out","contentId":"c1","b64":"aGk="}""" to Output("c1", "aGk="),
    """{"t":"size","contentId":"c1","cols":120,"rows":40}""" to SizeChanged("c1", 120, 40),
    """{"t":"detached","contentId":"c1","reason":"session ended"}""" to Detached("c1", "session ended"),
    """{"t":"suggest","id":3,"contentId":"c1","suggestions":["git status","/btw"]}""" to
      Suggestions(3, "c1", listOf("git status", "/btw")),
    """{"t":"watch","id":5,"on":true}""" to WatchReply(5, true),
    """{"t":"tab.new","id":4,"worktreeId":"w1","tabId":"t9","contentId":"c9"}""" to
      TabNewReply(id = 4, worktreeId = "w1", tabId = "t9", contentId = "c9"),
    """{"t":"image.paste","id":11,"contentId":"c1"}""" to ImagePasteReply(id = 11, contentId = "c1"),
    """{"t":"tab.close","id":6,"tabId":"t9","worktreeId":"w1"}""" to TabCloseReply(id = 6, tabId = "t9", worktreeId = "w1"),
    """{"t":"worktree.new","id":7,"repositoryId":"r1","worktreeId":"/w/x","name":"x","tabId":"t1","contentId":"c1"}""" to
      WorktreeNewReply(7, "r1", "/w/x", "x", tabId = "t1", contentId = "c1"),
    // Успех и без първия таб.
    """{"t":"worktree.new","id":7,"repositoryId":"r1","worktreeId":"/w/x","name":"x"}""" to WorktreeNewReply(7, "r1", "/w/x", "x"),
    """{"t":"worktree.delete","id":8,"worktreeId":"/w/x","repositoryId":"r1"}""" to WorktreeDeleteReply(8, "/w/x", "r1"),
  )

  @Test
  fun `грешките са с id или без, с познат, непознат или никакъв код`() {
    assertDecodes(
      """{"t":"error","id":4,"message":"boom"}""" to ErrorReply(4, "boom"),
      """{"t":"error","id":null,"message":"host offline"}""" to ErrorReply(null, "host offline"),
      """{"t":"error","message":"host offline"}""" to ErrorReply(null, "host offline"),
      """{"t":"error","id":null,"message":"terminal not ready","code":"resize_failed","contentId":"c1"}""" to
        ErrorReply(null, "terminal not ready", code = ErrorReply.RESIZE_FAILED, contentId = "c1"),
      """{"t":"error","id":2,"code":"attach_limit","contentId":"c9","message":"too many attached terminals"}""" to
        ErrorReply(2, "too many attached terminals", code = ErrorReply.ATTACH_LIMIT, contentId = "c9"),
      """{"t":"error","id":6,"message":"no such tab","code":"tab_invalid"}""" to
        ErrorReply(6, "no such tab", code = ErrorReply.TAB_INVALID),
      """{"t":"error","id":7,"message":"Branch name already exists: Choose another","code":"worktree_failed"}""" to
        ErrorReply(7, "Branch name already exists: Choose another", code = "worktree_failed"),
      // Непознат код се чете като низ: екранът показва message.
      """{"t":"error","id":7,"message":"nope","code":"brand_new"}""" to ErrorReply(7, "nope", code = "brand_new"),
    )
  }

  @Test
  fun `pong, непознат тип, счупен JSON и липсващо задължително поле се пропускат`() = listOf(
    "pong",
    "{not json",
    "[1,2]",
    """{"t":"conn.open"}""",
    """{"t":"attached","contentId":"c"}""",
    // Без contentId отговорът е безполезен: би отворил празен терминал.
    """{"t":"tab.new","id":4,"worktreeId":"w1","tabId":"t9"}""",
    """{"t":"worktree.new","id":7,"repositoryId":"r1"}""",
    """{"t":"worktree.delete","id":8}""",
  ).forEach { assertNull(it, ProtocolCodec.decode(it)) }

  // ---- заявки ----

  @Test
  fun `излизащите съобщения са точно като в протокола`() {
    assertEncodes(
      HelloRequest() to """{"t":"hello","v":1}""",
      ListRequest(1) to """{"t":"list","id":1}""",
      AttachRequest(id = 2, contentId = "c") to """{"t":"attach","id":2,"contentId":"c","scrollback":500}""",
      DetachRequest("c") to """{"t":"detach","contentId":"c"}""",
      InputRequest("c", "DQ==") to """{"t":"input","contentId":"c","b64":"DQ=="}""",
      SuggestRequest(3, "c") to """{"t":"suggest","id":3,"contentId":"c"}""",
      ResizeRequest(contentId = "c", cols = 64, rows = 38) to """{"t":"resize","contentId":"c","cols":64,"rows":38}""",
      // Началният размер — двете полета заедно; без мярка се изпускат, а не пращат null.
      TabNewRequest(4, "w1") to """{"t":"tab.new","id":4,"worktreeId":"w1"}""",
      TabNewRequest(4, "w1", cols = 120, rows = 113) to """{"t":"tab.new","id":4,"worktreeId":"w1","cols":120,"rows":113}""",
      ImagePasteRequest(11, "c1", "/9j/") to """{"t":"image.paste","id":11,"contentId":"c1","b64":"/9j/"}""",
      TabCloseRequest(6, "t9") to """{"t":"tab.close","id":6,"tabId":"t9"}""",
      WorktreeNewRequest(7, "r1", "feature-x") to """{"t":"worktree.new","id":7,"repositoryId":"r1","name":"feature-x"}""",
      WorktreeNewRequest(7, "r1", "feature-x", cols = 90, rows = 30) to
        """{"t":"worktree.new","id":7,"repositoryId":"r1","name":"feature-x","cols":90,"rows":30}""",
      WorktreeDeleteRequest(8, "/w/x") to """{"t":"worktree.delete","id":8,"worktreeId":"/w/x"}""",
      WorktreesRefreshRequest(9) to """{"t":"worktrees.refresh","id":9}""",
    )
    // Дума по дума: редът на полетата е като в протокола.
    assertEquals("""{"t":"watch","id":5,"on":true}""", ProtocolCodec.encode(WatchRequest(5, true)))
    assertEquals(
      """{"t":"attach","id":2,"contentId":"c","scrollback":500,"keep":true}""",
      ProtocolCodec.encode(AttachRequest(2, "c", keep = true)),
    )
    assertEquals("""{"t":"attach","id":2,"contentId":"c","scrollback":500}""", ProtocolCodec.encode(AttachRequest(2, "c")))
  }

  // ---- пропуснати елементи ----
  //
  // Лош елемент на масив се пропуска сам, не целият кадър, и се докладва с пътя си — и в `list`, и в
  // `hello`, и в `relay`.

  /** Чете кадъра и проверява, че са пропуснати точно [skipped]. */
  private fun decodeSkipping(text: String, vararg skipped: String): ServerMessage? {
    val paths = mutableListOf<String>()
    val reply = ProtocolCodec.decode(text) { paths += it }
    assertEquals(skipped.toList(), paths)
    return reply
  }

  private fun worktreesSkipping(worktrees: String, vararg skipped: String): List<Worktree> {
    val list = decodeSkipping("""{"t":"list","repos":[{"id":"r","name":"repo","worktrees":[$worktrees]}]}""", *skipped)
    return (list as ListReply).repos.single().worktrees
  }

  private fun tabsSkipping(tabs: String, vararg skipped: String): List<Tab> =
    worktreesSkipping("""{"id":"w","name":"main","tabs":[$tabs]}""", *skipped).single().tabs

  @Test
  fun `лош таб или агент се пропуска сам`() {
    val noContentId = tabsSkipping(
      """{"id":"t1","contentId":"c1"},{"id":"t2"},{"id":"t3","contentId":"c3"}""",
      "repos[0].worktrees[0].tabs[1]",
    )
    assertEquals(listOf("c1", "c3"), noContentId.map { it.contentId })

    val wrongType = tabsSkipping(
      """{"id":"t1","contentId":"c1","focused":"yes"},{"id":"t2","contentId":"c2","title":null}""",
      "repos[0].worktrees[0].tabs[0]",
    )
    assertEquals(listOf("t2"), wrongType.map { it.id })

    // `busy` казва, че затварянето на таба би прекъснало програма; стар host го изпуска.
    val busy = tabsSkipping(
      """{"id":"t1","contentId":"c1","busy":true},{"id":"t2","contentId":"c2"},{"id":"t3","contentId":"c3","busy":"yes"}""",
      "repos[0].worktrees[0].tabs[2]",
    )
    assertEquals(listOf(true, null), busy.map { it.busy })

    val badAgent = tabsSkipping(
      """{"id":"t1","contentId":"c1","agents":[{"agent":"claude"},{"agent":"codex","activity":"idle"}]}""",
      "repos[0].worktrees[0].tabs[0].agents[0]",
    )
    assertEquals(listOf(AgentBadge("codex", "idle")), badAgent.single().agents)
  }

  @Test
  fun `worktree, repository, секция или loadFailure с лошо поле се пропуска, другите остават`() {
    assertEquals(listOf("w"), worktreesSkipping("""{"id":"w","name":"main"}""").map { it.id })
    val notArray = worktreesSkipping("""{"id":"bad","name":"bad","tabs":"x"},{"id":"w","name":"main"}""", "repos[0].worktrees[0]")
    assertEquals(listOf("w"), notArray.map { it.id })

    val repos = decodeSkipping(
      """{"t":"list","repos":[
        {"name":"no id"},
        {"id":"r","name":"repo","rowIds":["w",{}],"worktrees":[{"id":"x"},{"id":"w","name":"main"}]}]}""",
      "repos[0]", "repos[1].rowIds[1]", "repos[1].worktrees[0]",
    ) as ListReply
    val repo = repos.repos.single()
    assertEquals("r", repo.id)
    assertEquals(listOf("w"), repo.rowIds)
    assertEquals(listOf("w"), repo.worktrees.map { it.id })

    val sections = decodeSkipping(
      """{"t":"list","repos":[],"sections":[{"title":"no kind"},{"kind":"active","worktreeIds":["a",{},"b"]}],
        "loadFailures":[{"message":"no id"},{"repositoryId":"r2","message":"boom"}]}""",
      "sections[0]", "sections[1].worktreeIds[1]", "loadFailures[0]",
    ) as ListReply
    assertEquals(listOf(SidebarSection(kind = "active", worktreeIds = listOf("a", "b"))), sections.sections)
    assertEquals(listOf(LoadFailure("r2", "boom")), sections.loadFailures)

    assertNull("repos не е масив", ProtocolCodec.decode("""{"t":"list","repos":{"id":"r"}}"""))
  }

  @Test
  fun `лош елемент в caps, lan addrs или hosts се пропуска сам`() {
    val hello = decodeSkipping(
      """{"t":"hello","v":1,"caps":["watch",5,"attach.keep"],
        "lan":{"addrs":["10.0.0.2",{}],"port":8788,"fp":"ab","fpMac":"cd"}}""",
      "caps[1]", "lan.addrs[1]",
    ) as HelloReply
    assertEquals(listOf("watch", "attach.keep"), hello.caps)
    assertEquals(listOf("10.0.0.2"), hello.lan!!.addrs)

    val relay = decodeSkipping("""{"t":"relay","hostOnline":true,"hosts":[{"id":"a"},{"name":"no id"}]}""", "hosts[1]")
    assertEquals(RelayStatus(true, hosts = listOf(HostInfo("a"))), relay)
  }
}
