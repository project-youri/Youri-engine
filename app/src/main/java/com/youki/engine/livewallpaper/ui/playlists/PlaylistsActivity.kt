package com.youki.engine.livewallpaper.ui.playlists

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.PopupMenu
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.youki.engine.R
import com.youki.engine.activities.BaseActivity
import com.youki.engine.livewallpaper.data.Playlist
import com.youki.engine.livewallpaper.data.PlaylistDef
import com.youki.engine.livewallpaper.data.PlaylistStore
import com.youki.engine.livewallpaper.data.VideoFile
import com.youki.engine.livewallpaper.data.VideoFileStore
import com.youki.engine.livewallpaper.ui.gallery.GalleryActivity
import com.youki.engine.utils.MainNav
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The Playlists tab: make lists of wallpapers that change by themselves. */
class PlaylistsActivity : BaseActivity() {

    private val lists = mutableListOf<PlaylistDef>()
    private val adapter = RowAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_playlists)
        MainNav.attach(this, MainNav.Tab.PLAYLISTS)

        findViewById<RecyclerView>(R.id.pl_list).apply {
            layoutManager = LinearLayoutManager(this@PlaylistsActivity)
            adapter = this@PlaylistsActivity.adapter
        }
        findViewById<View>(R.id.pl_new).setOnClickListener { askName(R.string.ye_pl_new, "") { name ->
            lists.add(PlaylistDef(name)); persist(); addWallpapers(lists.last())
        } }
        lists.addAll(PlaylistStore.load(this))
        refresh()
    }

    private fun persist() { PlaylistStore.save(this, lists); refresh() }

    private fun refresh() {
        findViewById<View>(R.id.pl_empty).visibility = if (lists.isEmpty()) View.VISIBLE else View.GONE
        adapter.notifyDataSetChanged()
    }

    private fun askName(title: Int, initial: String, done: (String) -> Unit) {
        val input = EditText(this).apply { setText(initial); hint = getString(R.string.ye_pl_name) }
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) done(name)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** All wallpapers in the library (read off the main thread). */
    private fun withLibrary(then: (List<VideoFile>) -> Unit) {
        lifecycleScope.launch {
            val all = withContext(Dispatchers.IO) { VideoFileStore.listVideos(applicationContext) }
            then(all)
        }
    }

    private fun addWallpapers(p: PlaylistDef) = withLibrary { all ->
        val names = all.map { it.displayName }.toTypedArray()
        val checked = BooleanArray(all.size) { all[it].uri in p.uris }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.ye_pl_add)
            .setMultiChoiceItems(names, checked) { _, i, on -> checked[i] = on }
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val picked = all.filterIndexed { i, _ -> checked[i] }.map { it.uri }
                // Wallpapers already in the list keep their place; new ones go to the end.
                p.uris = (p.uris.filter { it in picked } + picked.filter { it !in p.uris }).toMutableList()
                persist()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun removeWallpapers(p: PlaylistDef) = withLibrary { all ->
        val items = p.uris.map { u -> all.firstOrNull { it.uri == u }?.displayName ?: u.substringAfterLast('/') }
        val checked = BooleanArray(items.size)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.ye_pl_remove)
            .setMultiChoiceItems(items.toTypedArray(), checked) { _, i, on -> checked[i] = on }
            .setPositiveButton(android.R.string.ok) { _, _ ->
                p.uris = p.uris.filterIndexed { i, _ -> !checked[i] }.toMutableList()
                persist()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun chooseInterval(p: PlaylistDef) {
        val options = listOf(5, 15, 30, 60, 180)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.ye_pl_interval)
            .setSingleChoiceItems(options.map { getString(R.string.ye_pl_every, it) }.toTypedArray(), options.indexOf(p.minutes)) { d, i ->
                p.minutes = options[i]; d.dismiss(); persist()
            }
            .show()
    }

    private fun play(p: PlaylistDef) = withLibrary { all ->
        val existing = p.uris.filter { u -> all.any { it.uri == u } }
        if (existing.size < 2) { Toast.makeText(this, R.string.ye_pl_need_two, Toast.LENGTH_LONG).show(); return@withLibrary }
        Playlist.start(this, existing, p.minutes, p.shuffle)
        // The Library applies the first wallpaper (it knows how to pick the screen and finish preparing it).
        startActivity(
            Intent(this, GalleryActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("apply_uri", if (p.shuffle) existing.random() else existing.first())
        )
    }

    private fun showMenu(anchor: View, p: PlaylistDef) {
        PopupMenu(this, anchor).apply {
            menu.add(0, 1, 1, R.string.ye_pl_add)
            menu.add(0, 2, 2, R.string.ye_pl_remove)
            menu.add(0, 3, 3, R.string.ye_pl_interval)
            menu.add(0, 4, 4, R.string.ye_pl_shuffle).apply { isCheckable = true; isChecked = p.shuffle }
            menu.add(0, 5, 5, R.string.ye_pl_rename)
            menu.add(0, 6, 6, R.string.ye_pl_delete)
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> addWallpapers(p)
                    2 -> removeWallpapers(p)
                    3 -> chooseInterval(p)
                    4 -> { p.shuffle = !p.shuffle; persist() }
                    5 -> askName(R.string.ye_pl_rename, p.name) { p.name = it; persist() }
                    6 -> MaterialAlertDialogBuilder(this@PlaylistsActivity)
                        .setMessage(R.string.ye_pl_confirm_delete)
                        .setPositiveButton(R.string.ye_pl_delete) { _, _ -> lists.remove(p); persist() }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
                true
            }
        }.show()
    }

    private inner class RowAdapter : RecyclerView.Adapter<RowAdapter.Row>() {
        inner class Row(v: View) : RecyclerView.ViewHolder(v) {
            val title: TextView = v.findViewById(R.id.pl_title)
            val sub: TextView = v.findViewById(R.id.pl_sub)
            val play: View = v.findViewById(R.id.pl_play)
            val more: View = v.findViewById(R.id.pl_more)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Row(LayoutInflater.from(parent.context).inflate(R.layout.item_playlist, parent, false))

        override fun getItemCount() = lists.size

        override fun onBindViewHolder(h: Row, position: Int) {
            val p = lists[position]
            h.title.text = p.name
            h.sub.text = buildString {
                append(getString(R.string.ye_pl_items, p.uris.size))
                append(" · ").append(getString(R.string.ye_pl_every, p.minutes))
                if (p.shuffle) append(" · ").append(getString(R.string.ye_pl_random))
            }
            h.play.setOnClickListener { play(p) }
            h.more.setOnClickListener { showMenu(it, p) }
        }
    }
}
