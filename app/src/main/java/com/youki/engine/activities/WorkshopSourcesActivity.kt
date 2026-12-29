package com.youki.engine.activities

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import com.youki.engine.R
import com.youki.engine.workshop.data.WorkshopSource
import com.youki.engine.workshop.data.WorkshopSourceDao
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * WorkshopSourcesActivity — the Workshop sources management screen
 *
 * - ONE list of sites (there is a single category: wallpapers — no extra categories can be created)
 * - Add a site / edit it / delete it
 * - Enable/disable sources
 */
class WorkshopSourcesActivity : BaseActivity() {

    companion object { private const val SINGLE_TYPE = "WALLPAPER" }

    private lateinit var recyclerView   : RecyclerView
    private lateinit var fabAdd         : ExtendedFloatingActionButton
    private lateinit var emptyView      : TextView

    private lateinit var dao: WorkshopSourceDao

    private var allSources  : List<WorkshopSource> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_workshop_sources)

        recyclerView    = findViewById(R.id.sources_recycler)
        fabAdd          = findViewById(R.id.fab_add_source)
        emptyView       = findViewById(R.id.sources_empty)
        dao             = WorkshopSourceDao(applicationContext)

        recyclerView.layoutManager = LinearLayoutManager(this)
        fabAdd.setOnClickListener { showAddDialog() }
        loadSources()
    }

    private fun loadSources() {
        lifecycleScope.launch {
            allSources = try {
                dao.observeAll().first()
            } catch (e: Exception) {
                dao.getAllEnabled()
            }
            runOnUiThread { refreshList() }
        }
    }

    private fun refreshList() {
        val filtered = allSources

        emptyView.visibility    = if (filtered.isEmpty()) View.VISIBLE else View.GONE
        recyclerView.visibility = if (filtered.isEmpty()) View.GONE    else View.VISIBLE

        recyclerView.adapter = SourcesAdapter(filtered,
            onToggle = { source, enabled -> toggleSource(source, enabled) },
            onDelete = { source -> deleteSource(source) },
            onEdit   = { source -> editSource(source) }
        )
    }

    // ════════════════════════════════════════════════════════════════════════
    // Add a new source
    // ════════════════════════════════════════════════════════════════════════

    private fun showAddDialog() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_add_workshop_source, null)
        val nameEdit = view.findViewById<TextInputEditText>(R.id.add_source_name)
        val urlEdit  = view.findViewById<TextInputEditText>(R.id.add_source_url)

        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.add_new_source))
            .setView(view)
            .setPositiveButton(getString(R.string.add)) { _, _ ->
                val name = nameEdit.text?.toString()?.trim() ?: ""
                val url  = normalizeSourceUrl(urlEdit.text?.toString() ?: "")

                when (validateSourceFields(name, url)) {
                    "NAME_BLANK"  -> { snack(getString(R.string.enter_source_name)); return@setPositiveButton }
                    "URL_INVALID" -> { snack(getString(R.string.enter_valid_url)); return@setPositiveButton }
                }

                addSource(WorkshopSource(
                    searchUrlTemplate = buildSearchUrlTemplate(url),
                    browseUrlTemplate = url.substringBefore("?"),
                    displayName       = name,
                    contentType       = SINGLE_TYPE,
                    isCustom          = true,
                    isEnabled         = true
                ))
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    // ════════════════════════════════════════════════════════════════════════
    // DB Operations
    // ════════════════════════════════════════════════════════════════════════

    private fun addSource(source: WorkshopSource) {
        lifecycleScope.launch {
            val result = dao.addCustomSource(source)
            allSources = try { dao.observeAll().first() } catch (e: Exception) { dao.getAllEnabled() }
            runOnUiThread {
                snack(if (result != -1L) getString(R.string.source_added_success, source.displayName) else getString(R.string.source_already_exists))
                refreshList()
            }
        }
    }

    private fun deleteSource(source: WorkshopSource) {
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.delete_source_confirm_title, source.displayName))
            .setMessage(getString(R.string.delete_source_confirm_message))
            .setPositiveButton(getString(R.string.delete)) { _, _ ->
                lifecycleScope.launch {
                    dao.delete(source)
                    allSources = try { dao.observeAll().first() } catch (e: Exception) { dao.getAllEnabled() }
                    runOnUiThread {
                        snack(getString(R.string.deleted_successfully))
                                refreshList()
                    }
                }
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    private fun editSource(source: WorkshopSource) {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_add_workshop_source, null)
        val nameEdit = view.findViewById<TextInputEditText>(R.id.add_source_name)
        val urlEdit  = view.findViewById<TextInputEditText>(R.id.add_source_url)
        nameEdit.setText(source.displayName)
        urlEdit.setText(source.browseUrlTemplate ?: source.searchUrlTemplate)

        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.edit_source_title, source.displayName))
            .setView(view)
            .setPositiveButton(getString(R.string.save)) { _, _ ->
                val name = nameEdit.text?.toString()?.trim() ?: ""
                val url  = normalizeSourceUrl(urlEdit.text?.toString() ?: "")

                when (validateSourceFields(name, url)) {
                    "NAME_BLANK"  -> { snack(getString(R.string.enter_source_name)); return@setPositiveButton }
                    "URL_INVALID" -> { snack(getString(R.string.enter_valid_url)); return@setPositiveButton }
                }

                lifecycleScope.launch {
                    dao.delete(source)
                    dao.addCustomSource(source.copy(
                        displayName       = name,
                        browseUrlTemplate = url,
                        searchUrlTemplate = buildSearchUrlTemplate(url),
                        contentType       = SINGLE_TYPE,
                        isCustom          = true
                    ))
                    allSources = try { dao.observeAll().first() } catch (e: Exception) { dao.getAllEnabled() }
                    runOnUiThread {
                        snack(getString(R.string.edited_successfully))
                        refreshList()
                    }
                }
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    private fun toggleSource(source: WorkshopSource, enabled: Boolean) {
        lifecycleScope.launch {
            dao.setEnabled(source.searchUrlTemplate, enabled)
        }
    }

    // ════════════════════════════════════════════════════════════════════════
    // Helpers
    // ════════════════════════════════════════════════════════════════════════

    private fun typeDisplayName(type: String) = when (type) {
        "WALLPAPER" -> getString(R.string.workshop_type_wallpapers)
        else        -> type
    }

    private fun snack(msg: String) =
        Snackbar.make(recyclerView, msg, Snackbar.LENGTH_SHORT).show()

    // ── Source form helpers ──────────────────────────────────────────────

    private fun normalizeSourceUrl(url: String): String {
        val trimmed = url.trim()
        return if (trimmed.isNotEmpty() && !trimmed.startsWith("http")) "https://$trimmed" else trimmed
    }

    private fun buildSearchUrlTemplate(url: String): String = when {
        url.contains("%s") -> url
        url.contains("?")  -> "$url&q=%s"
        else                -> "$url?q=%s"
    }

    /** Returns "NAME_BLANK"/"URL_INVALID", or null if valid. */
    private fun validateSourceFields(name: String, url: String): String? = when {
        name.trim().isEmpty() -> "NAME_BLANK"
        url.trim().isEmpty() || !url.startsWith("http") -> "URL_INVALID"
        else -> null
    }

    // ════════════════════════════════════════════════════════════════════════
    // Adapter
    // ════════════════════════════════════════════════════════════════════════

    inner class SourcesAdapter(
        private val sources : List<WorkshopSource>,
        private val onToggle: (WorkshopSource, Boolean) -> Unit,
        private val onDelete: (WorkshopSource) -> Unit,
        private val onEdit  : (WorkshopSource) -> Unit
    ) : RecyclerView.Adapter<SourcesAdapter.VH>() {

        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val name   : TextView = view.findViewById(R.id.source_item_name)
            val type   : TextView = view.findViewById(R.id.source_item_type)
            val url    : TextView = view.findViewById(R.id.source_item_url)
            val badge  : TextView = view.findViewById(R.id.source_item_badge)
            val toggle : com.google.android.material.materialswitch.MaterialSwitch = view.findViewById(R.id.source_item_toggle)
            val btnDel : MaterialButton = view.findViewById(R.id.source_item_delete)
            val btnEdit: MaterialButton = view.findViewById(R.id.source_item_edit)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(LayoutInflater.from(parent.context)
                .inflate(R.layout.item_workshop_source, parent, false))

        override fun getItemCount() = sources.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val src = sources[position]
            holder.name.text  = src.displayName
            holder.type.visibility = View.GONE          // one category only: nothing to show
            holder.url.text   = src.browseUrlTemplate ?: src.searchUrlTemplate
            holder.badge.text = if (src.isCustom) getString(R.string.custom) else getString(R.string.default_label)
            holder.badge.alpha = if (src.isCustom) 1f else 0.5f

            holder.toggle.isChecked = src.isEnabled
            holder.toggle.setOnCheckedChangeListener { _, checked -> onToggle(src, checked) }

            holder.btnDel.visibility  = View.VISIBLE
            holder.btnEdit.visibility = View.VISIBLE
            holder.btnDel.setOnClickListener  { onDelete(src) }
            holder.btnEdit.setOnClickListener { onEdit(src) }
        }
    }
}
