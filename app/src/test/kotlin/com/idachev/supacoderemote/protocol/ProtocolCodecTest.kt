package com.idachev.supacoderemote.protocol

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Примерите са от docs/remote-access-protocol.md в repo-то на Supacode, дума по дума. */
class ProtocolCodecTest {

  private fun json(text: String): JsonElement = Json.parseToJsonElement(text)

  private fun assertSameJson(expected: String, actual: String) = assertEquals(json(expected), json(actual))

  @Test
  fun `relay съобщението казва дали Mac-ът е онлайн`() {
    assertEquals(RelayStatus(true), ProtocolCodec.decode("""{"t":"relay","hostOnline":true}"""))
    assertEquals(RelayStatus(false), ProtocolCodec.decode("""{"t":"relay","hostOnline":false}"""))
  }

  @Test
  fun `hello от host-а носи името на Mac-а`() {
    assertEquals(HelloReply(1, "Mac mini"), ProtocolCodec.decode("""{"t":"hello","v":1,"host":"Mac mini"}"""))
  }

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
    val reply = ProtocolCodec.decode(text) as ListReply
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
    assertEquals(false, tab.readOnly)
    assertEquals(AgentBadge("claude", "busy|awaitingInput|idle|error|compacting"), tab.agents.single())
    assertEquals(AgentActivity.UNKNOWN, AgentActivity.of(tab.agents.single().activity))
  }

  @Test
  fun `list без group и title — изпуснатите полета са null`() {
    val text = """{"t":"list","id":8,"repos":[{"id":"r","name":"n","worktrees":[
      {"id":"w","name":"feature","branch":"feature","status":"unpinned","focused":false,"working":false,"tabs":[]}]}]}"""
    val repo = (ProtocolCodec.decode(text) as ListReply).repos.single()
    assertNull(repo.group)
    assertNull(repo.worktrees.single().title)
    assertEquals("feature", repo.worktrees.single().displayName)
  }

  @Test
  fun `list с истински стойности и активностите от протокола`() {
    listOf(
      "busy" to AgentActivity.BUSY,
      "awaitingInput" to AgentActivity.AWAITING_INPUT,
      "idle" to AgentActivity.IDLE,
      "error" to AgentActivity.ERROR,
      "compacting" to AgentActivity.COMPACTING,
    ).forEach { (wire, activity) -> assertEquals(activity, AgentActivity.of(wire)) }
  }

  @Test
  fun `list с истински стойности и title null`() {
    val text = """{"t":"list","id":7,"repos":[{"id":"r","name":"n","worktrees":[
      {"id":"w","name":"main","branch":"main","status":"pinned","focused":false,"title":null,"working":false,
       "tabs":[{"id":"t","contentId":"c","title":"zsh","focused":false,"working":true,"readOnly":true,
                "agents":[{"agent":"codex","activity":"awaitingInput"}]}]}]}]}"""
    val wt = (ProtocolCodec.decode(text) as ListReply).repos.single().worktrees.single()
    assertNull(wt.title)
    assertEquals("main", wt.displayName)
    assertEquals(WorktreeStatus.PINNED, WorktreeStatus.of(wt.status))
    assertEquals(AgentActivity.AWAITING_INPUT, AgentActivity.of(wt.tabs.single().agents.single().activity))
    assertTrue(wt.tabs.single().readOnly)
  }

  @Test
  fun `sections и rowIds от примера се четат, а непознатите полета не пречат`() {
    val text = """{"t":"list","id":1,"repos":[
      {"id":"r1","name":"supacode","rowIds":["w1"],"worktrees":[{"id":"w1","name":"main","status":"main","tabs":[]}]}],
      "sections":[
        {"kind":"active","title":"Active","worktreeIds":["<worktree id>", "…"]},
        {"kind":"pinned","title":"Pinned","worktreeIds":["…"]},
        {"kind":"group","title":"Work","collapsed":true,"repositoryIds":["<repository id>"]},
        {"kind":"repository","repositoryId":"<repository id>","extra":1}
      ]}"""
    val reply = ProtocolCodec.decode(text) as ListReply
    assertEquals(listOf("w1"), reply.repos.single().rowIds)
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
  fun `list без sections и rowIds — стар host`() {
    val reply = ProtocolCodec.decode("""{"t":"list","id":2,"repos":[{"id":"r","name":"n"}]}""") as ListReply
    assertEquals(emptyList<SidebarSection>(), reply.sections)
    assertNull(reply.repos.single().rowIds)
  }

  @Test
  fun `attached out size detached`() {
    assertEquals(Attached(2, "c1", 180, 50), ProtocolCodec.decode("""{"t":"attached","id":2,"contentId":"c1","cols":180,"rows":50}"""))
    assertEquals(Output("c1", "aGk="), ProtocolCodec.decode("""{"t":"out","contentId":"c1","b64":"aGk="}"""))
    assertEquals(SizeChanged("c1", 120, 40), ProtocolCodec.decode("""{"t":"size","contentId":"c1","cols":120,"rows":40}"""))
    assertEquals(Detached("c1", "session ended"), ProtocolCodec.decode("""{"t":"detached","contentId":"c1","reason":"session ended"}"""))
  }

  @Test
  fun `suggest отговорът е списък от низове`() {
    assertEquals(
      Suggestions(3, "c1", listOf("git status", "/btw")),
      ProtocolCodec.decode("""{"t":"suggest","id":3,"contentId":"c1","suggestions":["git status","/btw"]}"""),
    )
  }

  @Test
  fun `error с id и без id`() {
    assertEquals(ErrorReply(4, "boom"), ProtocolCodec.decode("""{"t":"error","id":4,"message":"boom"}"""))
    assertEquals(ErrorReply(null, "host offline"), ProtocolCodec.decode("""{"t":"error","id":null,"message":"host offline"}"""))
    assertEquals(ErrorReply(null, "host offline"), ProtocolCodec.decode("""{"t":"error","message":"host offline"}"""))
  }

  /**
   * Отдалеченият клиент в Supacode (branch `remote-client-host`) добави `caps`, `layout`, нови
   * съобщения и кодове. Телефонът ползва само `caps`, `watch` и `attach keep`: останалите не бива
   * да чупят нищо.
   */
  @Test
  fun `новите полета и съобщения на отдалечения клиент не чупят decoder-а`() {
    val caps = listOf("attach.keep", "watch", "layout", "tab.close", "pane.split", "pane.close", "resize.hold")
    assertEquals(
      HelloReply(1, "Mac mini", caps = caps),
      ProtocolCodec.decode("""{"t":"hello","v":1,"host":"Mac mini","caps":["attach.keep","watch","layout","tab.close","pane.split","pane.close","resize.hold"]}"""),
    )
    val list = """
      {"t":"list","id":null,"repos":[{"id":"r","name":"n","worktrees":[{"id":"w","name":"main","tabs":[
        {"id":"t1","contentId":"c1","title":"zsh"},{"id":"t2","contentId":"c2","title":"claude"}],
        "layout":{"mode":"tabsPerSplit","activeGroupId":"main","groups":[{"id":"main","focusedPaneId":"p2",
          "tree":{"split":{"direction":"horizontal","ratio":0.5,"left":{"pane":"p1"},"right":{"pane":"p2"}}}}],
          "panes":[{"id":"p1","tabIds":["t1"],"selectedTabId":"t1"},{"id":"p2","tabIds":["t2"]}]}}]}]}
    """.trimIndent()
    val worktree = (ProtocolCodec.decode(list) as ListReply).repos.single().worktrees.single()
    assertEquals(listOf("c1", "c2"), worktree.tabs.map { it.contentId })
    assertEquals(
      ErrorReply(2, "too many attached terminals", "attach_limit", "c9"),
      ProtocolCodec.decode("""{"t":"error","id":2,"code":"attach_limit","contentId":"c9","message":"too many attached terminals"}"""),
    )
    assertNull(ProtocolCodec.decode("""{"t":"pane.split","id":7,"worktreeId":"w","paneId":"p","tabId":"t","contentId":"c"}"""))
    assertNull(ProtocolCodec.decode("""{"t":"pane.close","id":8,"paneId":"p","worktreeId":"w"}"""))
  }

  @Test
  fun `hello носи caps, без тях е празен списък`() {
    val hello = ProtocolCodec.decode("""{"t":"hello","v":1,"host":"Mac","caps":["attach.keep","watch","layout"]}""") as HelloReply
    assertEquals(listOf("attach.keep", "watch", "layout"), hello.caps)
    assertEquals(emptyList<String>(), (ProtocolCodec.decode("""{"t":"hello","v":1,"host":"Mac"}""") as HelloReply).caps)
  }

  @Test
  fun `watch заявка и отговор`() {
    assertEquals("""{"t":"watch","id":5,"on":true}""", ProtocolCodec.encode(WatchRequest(5, true)))
    assertEquals(WatchReply(5, true), ProtocolCodec.decode("""{"t":"watch","id":5,"on":true}"""))
  }

  @Test
  fun `attach с keep и без него`() {
    assertEquals(
      """{"t":"attach","id":2,"contentId":"c","scrollback":500,"keep":true}""",
      ProtocolCodec.encode(AttachRequest(2, "c", keep = true)),
    )
    assertEquals("""{"t":"attach","id":2,"contentId":"c","scrollback":500}""", ProtocolCodec.encode(AttachRequest(2, "c")))
  }

  @Test
  fun `attach_limit е грешка с contentId`() {
    val e = ProtocolCodec.decode("""{"t":"error","id":2,"code":"attach_limit","contentId":"c","message":"too many"}""") as ErrorReply
    assertEquals(ErrorReply.ATTACH_LIMIT, e.code)
    assertEquals("c", e.contentId)
  }

  @Test
  fun `pong непознат тип и счупен JSON се пропускат`() {
    assertNull(ProtocolCodec.decode("pong"))
    assertNull(ProtocolCodec.decode("""{"t":"conn.open"}"""))
    assertNull(ProtocolCodec.decode("""{"t":"attached","contentId":"c"}"""))
    assertNull(ProtocolCodec.decode("{not json"))
    assertNull(ProtocolCodec.decode("[1,2]"))
  }

  @Test
  fun `излизащите съобщения са точно като в протокола`() {
    assertSameJson("""{"t":"hello","v":1}""", ProtocolCodec.encode(HelloRequest()))
    assertSameJson("""{"t":"list","id":1}""", ProtocolCodec.encode(ListRequest(1)))
    assertSameJson(
      """{"t":"attach","id":2,"contentId":"c","scrollback":500}""",
      ProtocolCodec.encode(AttachRequest(id = 2, contentId = "c")),
    )
    assertSameJson("""{"t":"detach","contentId":"c"}""", ProtocolCodec.encode(DetachRequest("c")))
    assertSameJson("""{"t":"input","contentId":"c","b64":"DQ=="}""", ProtocolCodec.encode(InputRequest("c", "DQ==")))
    assertSameJson("""{"t":"suggest","id":3,"contentId":"c"}""", ProtocolCodec.encode(SuggestRequest(3, "c")))
  }

  @Test
  fun `tab new заявката е точно като в протокола`() {
    assertSameJson("""{"t":"tab.new","id":4,"worktreeId":"w1"}""", ProtocolCodec.encode(TabNewRequest(4, "w1")))
    // Началният размер — двете полета заедно; без мярка се изпускат, а не пращат null.
    assertSameJson(
      """{"t":"tab.new","id":4,"worktreeId":"w1","cols":120,"rows":113}""",
      ProtocolCodec.encode(TabNewRequest(4, "w1", cols = 120, rows = 113)),
    )
  }

  @Test
  fun `tab new отговорът носи tabId и contentId`() {
    assertEquals(
      TabNewReply(id = 4, worktreeId = "w1", tabId = "t9", contentId = "c9"),
      ProtocolCodec.decode("""{"t":"tab.new","id":4,"worktreeId":"w1","tabId":"t9","contentId":"c9"}"""),
    )
    // Грешката за tab.new е обикновен `error` със същото id.
    assertEquals(
      ErrorReply(4, "unknown worktree"),
      ProtocolCodec.decode("""{"t":"error","id":4,"message":"unknown worktree"}"""),
    )
    // Без contentId отговорът е безполезен — пропуска се, вместо да отвори празен терминал.
    assertNull(ProtocolCodec.decode("""{"t":"tab.new","id":4,"worktreeId":"w1","tabId":"t9"}"""))
  }

  @Test
  fun `tab close заявката и отговорът са точно като в протокола`() {
    assertSameJson("""{"t":"tab.close","id":6,"tabId":"t9"}""", ProtocolCodec.encode(TabCloseRequest(6, "t9")))
    assertEquals(
      TabCloseReply(id = 6, tabId = "t9", worktreeId = "w1"),
      ProtocolCodec.decode("""{"t":"tab.close","id":6,"tabId":"t9","worktreeId":"w1"}"""),
    )
    assertEquals(
      ErrorReply(6, "no such tab", code = ErrorReply.TAB_INVALID),
      ProtocolCodec.decode("""{"t":"error","id":6,"message":"no such tab","code":"tab_invalid"}"""),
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

  @Test
  fun `worktree new заявката е точно като в протокола`() {
    assertSameJson(
      """{"t":"worktree.new","id":7,"repositoryId":"r1","name":"feature-x","cols":90,"rows":30}""",
      ProtocolCodec.encode(WorktreeNewRequest(7, "r1", "feature-x", cols = 90, rows = 30)),
    )
    assertSameJson(
      """{"t":"worktree.new","id":7,"repositoryId":"r1","name":"feature-x"}""",
      ProtocolCodec.encode(WorktreeNewRequest(7, "r1", "feature-x")),
    )
  }

  @Test
  fun `worktree new отговорът е успех и без първия таб`() {
    assertEquals(
      WorktreeNewReply(7, "r1", "/w/x", "x", tabId = "t1", contentId = "c1"),
      ProtocolCodec.decode(
        """{"t":"worktree.new","id":7,"repositoryId":"r1","worktreeId":"/w/x","name":"x","tabId":"t1","contentId":"c1"}""",
      ),
    )
    assertEquals(
      WorktreeNewReply(7, "r1", "/w/x", "x"),
      ProtocolCodec.decode("""{"t":"worktree.new","id":7,"repositoryId":"r1","worktreeId":"/w/x","name":"x"}"""),
    )
    assertNull(ProtocolCodec.decode("""{"t":"worktree.new","id":7,"repositoryId":"r1"}"""))
    assertEquals(
      ErrorReply(7, "Branch name already exists: Choose another", code = "worktree_failed"),
      ProtocolCodec.decode("""{"t":"error","id":7,"message":"Branch name already exists: Choose another","code":"worktree_failed"}"""),
    )
  }

  @Test
  fun `worktree delete и worktrees refresh са точно като в протокола`() {
    assertSameJson("""{"t":"worktree.delete","id":8,"worktreeId":"/w/x"}""", ProtocolCodec.encode(WorktreeDeleteRequest(8, "/w/x")))
    assertSameJson("""{"t":"worktrees.refresh","id":9}""", ProtocolCodec.encode(WorktreesRefreshRequest(9)))
    assertEquals(
      WorktreeDeleteReply(8, "/w/x", "r1"),
      ProtocolCodec.decode("""{"t":"worktree.delete","id":8,"worktreeId":"/w/x","repositoryId":"r1"}"""),
    )
    assertNull(ProtocolCodec.decode("""{"t":"worktree.delete","id":8}"""))
  }

  @Test
  fun `list носи canDeleteWorktree, canRefreshWorktrees и loadFailures и стар host ги изпуска`() {
    val list = ProtocolCodec.decode(
      """{"t":"list","id":9,"canRefreshWorktrees":true,
        "loadFailures":[{"repositoryId":"/r/b","message":"not a git repository"}],
        "repos":[{"id":"a","name":"a","worktrees":[{"id":"w1","name":"main"},{"id":"w2","name":"x","canDeleteWorktree":true}]}]}""",
    ) as ListReply
    assertTrue(list.canRefreshWorktrees)
    assertEquals(listOf(LoadFailure("/r/b", "not a git repository")), list.loadFailures)
    assertEquals(listOf(false, true), list.repos.single().worktrees.map { it.canDeleteWorktree })
    val old = ProtocolCodec.decode("""{"t":"list","id":1,"repos":[]}""") as ListReply
    assertEquals(false, old.canRefreshWorktrees)
    assertEquals(emptyList<LoadFailure>(), old.loadFailures)
  }

  @Test
  fun `canCreateWorktree липсва при стар host и значи не`() {
    val list = ProtocolCodec.decode(
      """{"t":"list","id":1,"repos":[{"id":"a","name":"a","canCreateWorktree":true},{"id":"b","name":"b"}]}""",
    ) as ListReply
    assertEquals(listOf(true, false), list.repos.map { it.canCreateWorktree })
  }

  @Test
  fun `relay от нов relay носи свързания Mac и списъка с Mac-ове`() {
    val text = """{"t":"relay","hostOnline":true,"host":"3f9a0c1d2e4b5a69",
      "hosts":[{"id":"3f9a0c1d2e4b5a69","name":"Office Mac","online":true},{"id":"default","online":false}]}"""
    assertEquals(
      RelayStatus(
        hostOnline = true,
        host = "3f9a0c1d2e4b5a69",
        hosts = listOf(HostInfo("3f9a0c1d2e4b5a69", "Office Mac", true), HostInfo("default", null, false)),
      ),
      ProtocolCodec.decode(text),
    )
  }

  @Test
  fun `relay без hosts е стар relay, а празен списък е нов relay без Mac-ове`() {
    val old = ProtocolCodec.decode("""{"t":"relay","hostOnline":true}""") as RelayStatus
    assertNull(old.hosts)
    assertNull(old.host)
    val empty = ProtocolCodec.decode("""{"t":"relay","hostOnline":false,"hosts":[]}""") as RelayStatus
    assertEquals(emptyList<HostInfo>(), empty.hosts)
    assertNull(empty.host)
  }

  @Test
  fun `Mac в списъка без name и без online е без име и извън линия`() {
    val status = ProtocolCodec.decode("""{"t":"relay","hostOnline":false,"hosts":[{"id":"default"}]}""") as RelayStatus
    assertEquals(listOf(HostInfo("default", null, false)), status.hosts)
  }

  @Test
  fun `hello носи hostId на Mac-а, а без него е null`() {
    assertEquals(
      HelloReply(1, "Office Mac", hostId = "3f9a0c1d2e4b5a69"),
      ProtocolCodec.decode("""{"t":"hello","v":1,"host":"Office Mac","hostId":"3f9a0c1d2e4b5a69"}"""),
    )
    assertNull((ProtocolCodec.decode("""{"t":"hello","v":1,"host":"Mac"}""") as HelloReply).hostId)
  }

  @Test
  fun `hello носи версията на Supacode, а стар host я изпуска`() {
    assertEquals(
      "Supacode 0.11.5 (154)",
      (ProtocolCodec.decode("""{"t":"hello","v":1,"host":"Mac","app":"Supacode 0.11.5 (154)"}""") as HelloReply).app,
    )
    assertNull((ProtocolCodec.decode("""{"t":"hello","v":1,"host":"Mac"}""") as HelloReply).app)
  }

  @Test
  fun `error resize_failed носи code и contentId`() {
    assertEquals(
      ErrorReply(null, "terminal not ready", code = ErrorReply.RESIZE_FAILED, contentId = "c1"),
      ProtocolCodec.decode(
        """{"t":"error","id":null,"message":"terminal not ready","code":"resize_failed","contentId":"c1"}""",
      ),
    )
    // Непознат код се чете като низ: екранът показва message.
    assertEquals(
      ErrorReply(7, "nope", code = "brand_new"),
      ProtocolCodec.decode("""{"t":"error","id":7,"message":"nope","code":"brand_new"}"""),
    )
  }

  @Test
  fun `resize към host-а носи таба и новия размер`() {
    assertSameJson(
      """{"t":"resize","contentId":"c","cols":64,"rows":38}""",
      ProtocolCodec.encode(ResizeRequest(contentId = "c", cols = 64, rows = 38)),
    )
  }

  // КЛ3 (R31 на Mac клиента): лош елемент на масив в `list` се пропуска сам, не целият кадър.

  private fun decodeList(text: String): Pair<ListReply?, List<String>> {
    val skipped = mutableListOf<String>()
    val reply = ProtocolCodec.decode(text) { skipped += it } as ListReply?
    return reply to skipped
  }

  @Test
  fun `list с таб без contentId пропуска само този таб`() {
    val (reply, skipped) = decodeList(
      """{"t":"list","id":1,"repos":[{"id":"r","name":"repo","worktrees":[{"id":"w","name":"main","tabs":[
        {"id":"t1","contentId":"c1"},{"id":"t2"},{"id":"t3","contentId":"c3"}]}]}]}""",
    )
    assertEquals(listOf("c1", "c3"), reply!!.repos.single().worktrees.single().tabs.map { it.contentId })
    assertEquals(listOf("repos[0].worktrees[0].tabs[1]"), skipped)
  }

  @Test
  fun `лош агент пропуска само агента, табът остава`() {
    val (reply, skipped) = decodeList(
      """{"t":"list","repos":[{"id":"r","name":"repo","worktrees":[{"id":"w","name":"main","tabs":[
        {"id":"t1","contentId":"c1","agents":[{"agent":"claude"},{"agent":"codex","activity":"idle"}]}]}]}]}""",
    )
    val tab = reply!!.repos.single().worktrees.single().tabs.single()
    assertEquals(listOf(AgentBadge("codex", "idle")), tab.agents)
    assertEquals(listOf("repos[0].worktrees[0].tabs[0].agents[0]"), skipped)
  }

  @Test
  fun `worktree и repository без задължително поле се пропускат, другите остават`() {
    val (reply, skipped) = decodeList(
      """{"t":"list","repos":[
        {"name":"no id"},
        {"id":"r","name":"repo","rowIds":["w",{}],"worktrees":[{"id":"x"},{"id":"w","name":"main"}]}]}""",
    )
    val repo = reply!!.repos.single()
    assertEquals("r", repo.id)
    assertEquals(listOf("w"), repo.rowIds)
    assertEquals(listOf("w"), repo.worktrees.map { it.id })
    assertEquals(listOf("repos[0]", "repos[1].rowIds[1]", "repos[1].worktrees[0]"), skipped)
  }

  @Test
  fun `поле, което не е масив, прави собственика лош елемент`() {
    val (reply, skipped) = decodeList(
      """{"t":"list","repos":[{"id":"r","name":"repo","worktrees":[
        {"id":"bad","name":"bad","tabs":"x"},{"id":"w","name":"main"}]}]}""",
    )
    assertEquals(listOf("w"), reply!!.repos.single().worktrees.map { it.id })
    assertEquals(listOf("repos[0].worktrees[0]"), skipped)
  }

  @Test
  fun `поле с грешен тип прави елемента лош`() {
    val (reply, skipped) = decodeList(
      """{"t":"list","repos":[{"id":"r","name":"repo","worktrees":[
        {"id":"w","name":"main","tabs":[{"id":"t1","contentId":"c1","focused":"yes"},{"id":"t2","contentId":"c2","title":null}]}]}]}""",
    )
    assertEquals(listOf("t2"), reply!!.repos.single().worktrees.single().tabs.map { it.id })
    assertEquals(listOf("repos[0].worktrees[0].tabs[0]"), skipped)
  }

  @Test
  fun `repos, което не е масив, отхвърля целия кадър`() {
    val (reply, _) = decodeList("""{"t":"list","repos":{"id":"r"}}""")
    assertNull(reply)
  }

  @Test
  fun `секции и loadFailures пропускат лошите елементи`() {
    val (reply, skipped) = decodeList(
      """{"t":"list","repos":[],"sections":[{"title":"no kind"},{"kind":"active","worktreeIds":["a",{},"b"]}],
        "loadFailures":[{"message":"no id"},{"repositoryId":"r2","message":"boom"}]}""",
    )
    assertEquals(listOf(SidebarSection(kind = "active", worktreeIds = listOf("a", "b"))), reply!!.sections)
    assertEquals(listOf(LoadFailure("r2", "boom")), reply.loadFailures)
    assertEquals(listOf("sections[0]", "sections[1].worktreeIds[1]", "loadFailures[0]"), skipped)
  }

  @Test
  fun `здрав list не докладва пропуснати`() {
    val (reply, skipped) = decodeList(
      """{"t":"list","repos":[{"id":"r","name":"repo","worktrees":[{"id":"w","name":"main"}]}]}""",
    )
    assertEquals("w", reply!!.repos.single().worktrees.single().id)
    assertEquals(emptyList<String>(), skipped)
  }

  // КЛ7: същото за масивите в `hello` и `relay` (като `elements` в Mac клиента).

  private fun decodeWithSkips(text: String): Pair<ServerMessage?, List<String>> {
    val skipped = mutableListOf<String>()
    return ProtocolCodec.decode(text) { skipped += it } to skipped
  }

  @Test
  fun `hello с лош елемент в caps и lan addrs пропуска само тях`() {
    val (reply, skipped) = decodeWithSkips(
      """{"t":"hello","v":1,"caps":["watch",5,"attach.keep"],
        "lan":{"addrs":["10.0.0.2",{}],"port":8788,"fp":"ab","fpMac":"cd"}}""",
    )
    reply as HelloReply
    assertEquals(listOf("watch", "attach.keep"), reply.caps)
    assertEquals(listOf("10.0.0.2"), reply.lan!!.addrs)
    assertEquals(listOf("caps[1]", "lan.addrs[1]"), skipped)
  }

  @Test
  fun `relay с Mac без id пропуска само него`() {
    val (reply, skipped) = decodeWithSkips("""{"t":"relay","hostOnline":true,"hosts":[{"id":"a"},{"name":"no id"}]}""")
    assertEquals(RelayStatus(true, hosts = listOf(HostInfo("a"))), reply)
    assertEquals(listOf("hosts[1]"), skipped)
  }

  @Test
  fun `caps, което не е масив, отхвърля hello`() {
    assertNull(decodeWithSkips("""{"t":"hello","v":1,"caps":"watch"}""").first)
  }

  /** КЛ13: `busy` казва, че затварянето на таба би прекъснало програма; стар host го изпуска. */
  @Test
  fun `busy на таба се чете, а без него е null`() {
    val (reply, skipped) = decodeList(
      """{"t":"list","repos":[{"id":"r","name":"repo","worktrees":[{"id":"w","name":"main","tabs":[
        {"id":"t1","contentId":"c1","busy":true},{"id":"t2","contentId":"c2"},{"id":"t3","contentId":"c3","busy":"yes"}]}]}]}""",
    )
    assertEquals(listOf(true, null), reply!!.repos.single().worktrees.single().tabs.map { it.busy })
    assertEquals(listOf("repos[0].worktrees[0].tabs[2]"), skipped)
  }
}
