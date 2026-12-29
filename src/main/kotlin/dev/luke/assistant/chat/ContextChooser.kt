package dev.luke.assistant

import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.JBUI
import kotlinx.coroutines.*
import java.awt.BorderLayout
import java.awt.event.*
import javax.swing.*

internal fun chooseContext(project: Project, owner: JComponent, chosen: (Hit) -> Unit) {
    val query = JBTextField().apply { emptyText.text = "搜索文件或代码符号…" }
    val list = JBList<Hit>().apply {
        selectionMode = ListSelectionModel.SINGLE_SELECTION
        cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(l: JList<*>, value: Any?, i: Int, selected: Boolean, focus: Boolean): java.awt.Component {
                val hit = value as Hit
                val desc = if (hit.excerpt.isEmpty()) hit.path else hit.excerpt.take(36) + "  ·  " + hit.path + ":" + hit.line
                return super.getListCellRendererComponent(l, "  " + desc, i, selected, focus)
            }
        }
    }
    val content = JPanel(BorderLayout(0, 6)).apply {
        preferredSize = JBUI.size(395,285)
        border = JBUI.Borders.empty(6)
        add(query, BorderLayout.NORTH); add(JBScrollPane(list))
    }
    val popup = JBPopupFactory.getInstance().createComponentPopupBuilder(content, query)
        .setRequestFocus(true).setResizable(true).setCancelOnClickOutside(true).createPopup()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.EDT)
    com.intellij.openapi.util.Disposer.register(popup, com.intellij.openapi.Disposable { scope.cancel() })
    val search = ProjectSearch(ProjectFiles(project, project.policy()))
    var job: Job? = null
    fun update() {
        job?.cancel()
        val q = query.text.trim()
        list.emptyText.text = "搜索中…"
        list.setListData(emptyArray<Hit>())
        job = scope.launch {
            delay(180)
            try {
                val paths = search.search("search_files",q,16)
                val symbols = if (q.isBlank()) emptyList() else search.search("find_symbol",q,14, partialSymbol = true)
                list.setListData((symbols + paths).toTypedArray())
                if (list.model.size > 0) list.selectedIndex = 0
                list.emptyText.text = "没有匹配的文件或符号"
            } catch (ex: CancellationException) { throw ex }
            catch (ex: Exception) { list.emptyText.text = problem(ex) }
        }
    }
    fun accept() {
        val hit = list.selectedValue ?: return
        popup.cancel()
        chosen(hit)
    }
    query.document.onChange { update() }
    query.addActionListener { accept() }
    query.addKeyListener(object : KeyAdapter() {
        override fun keyPressed(e: KeyEvent) {
            if (e.keyCode !in listOf(KeyEvent.VK_UP, KeyEvent.VK_DOWN) || list.model.size == 0) return
            list.selectedIndex = (list.selectedIndex + if (e.keyCode == KeyEvent.VK_UP) -1 else 1).mod(list.model.size)
            list.ensureIndexIsVisible(list.selectedIndex); e.consume()
        }
    })
    list.addMouseListener(object : MouseAdapter() {
        override fun mouseClicked(e: MouseEvent) { if (list.locationToIndex(e.point) >= 0) accept() }
    })
    update()
    popup.showInCenterOf(owner)
}
