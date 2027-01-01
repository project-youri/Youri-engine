package com.youki.engine.livewallpaper.ui.playlists

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.youki.engine.R
import com.youki.engine.activities.BaseActivity
import com.youki.engine.livewallpaper.data.Playlist
import com.youki.engine.livewallpaper.data.PlaylistDef
import com.youki.engine.livewallpaper.data.PlaylistStore
import com.youki.engine.livewallpaper.data.VideoFile
import com.youki.engine.livewallpaper.data.VideoFileStore
import com.youki.engine.livewallpaper.ui.editor.EditorActivity
import com.youki.engine.livewallpaper.ui.gallery.GalleryActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One playlist: its wallpapers as pictures, each can be edited, moved or removed. */
class PlaylistDetailActivity : BaseActivity() {

    private var index = -1
    private var lists = mutableListOf<PlaylistDef>()
    private var library = listOf<VideoFile>()
    private val adapter = TileAdapter()
    private val list get() = lists[index]

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_playlist_detail)
        index = intent.getIntExtra(EXTRA_INDEX, -1)
        lists = PlaylistStore.load(this)
        if (index !in lists.indices) { finish(); return }

        val toolbar = findViewById<MaterialToolbar>(R.id.pd_toolbar)
        toolbar.setNavigationOnClickListener { finish() }
        listOf(R.string.ye_pl_interval, R.string.ye_pl_shuffle, R.string.ye_pl_rename, R.string.ye_pl_delete)
            .forEachIndexed { i, title -> toolbar.menu.add(0, i, i, title).setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER) }
        toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                0 -> chooseInterval()
                1 -> { list.shuffle = !list.shuffle; save() }
                2 -> rename()
                3 -> confirmDelete()
            }
            true
        }
        findViewById<RecyclerView>(R.id.pd_grid).apply {
            layoutManager = GridLayoutManager(this@PlaylistDetailActivity, (resources.configuration.screenWidthDp / 170).coerceIn(2, 6))
            adapter = this@PlaylistDetailActivity.adapter
        }
        findViewById<View>(R.id.pd_add).setOnClickListener { pick() }
        findViewById<View>(R.id.pd_play).setOnClickListener { play() }

        lifecycleScope.launch {
            library = withContext(Dispatchers.IO) { VideoFileStore.listVideos(applicationContext) }
            show()
            if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_PLAY, false)) play()
            else if (savedInstanceState == null && list.uris.isEmpty()) pick()
        }
    }

    private fun name(uri: String) = Uri.decode(library.firstOrNull { it.uri == uri }?.displayName ?: uri.substringAfterLast('/'))

    private fun show() {
        findViewById<MaterialToolbar>(R.id.pd_toolbar).title = list.name
        findViewById<TextView>(R.id.pd_sub).text = buildString {
            append(getString(R.string.ye_pl_items, list.uris.size))
            append(" · ").append(getString(R.string.ye_pl_every, list.minutes))
            if (list.shuffle) append(" · ").append(getString(R.string.ye_pl_random))
        }
        adapter.notifyDataSetChanged()
    }

    private fun save() { PlaylistStore.save(this, lists); show() }

    private fun chooseInterval() {
        val options = listOf(5, 15, 30, 60, 180)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.ye_pl_interval)
            .setSingleChoiceItems(options.map { getString(R.string.ye_pl_every, it) }.toTypedArray(), options.indexOf(list.minutes)) { d, i ->
                list.minutes = options[i]; d.dismiss(); save()
            }
            .show()
    }

    private fun rename() {
        val input = EditText(this).apply { setText(list.name) }
        MaterialAlertDialogBuilder(this).setTitle(R.string.ye_pl_rename).setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val n = input.text.toString().trim()
                if (n.isNotEmpty()) { list.name = n; save() }
            }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun confirmDelete() {
        MaterialAlertDialogBuilder(this).setMessage(R.string.ye_pl_confirm_delete)
            .setPositiveButton(R.string.ye_pl_delete) { _, _ -> lists.removeAt(index); PlaylistStore.save(this, lists); finish() }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    /** Choose wallpapers by their pictures; the number shows the order they will play in. */
    private fun pick() {
        if (library.isEmpty()) return
        val chosen = LinkedHashSet(list.uris)
        val grid = RecyclerView(this).apply {
            layoutManager = GridLayoutManager(this@PlaylistDetailActivity, (resources.configuration.screenWidthDp / 150).coerceIn(2, 6))
            setPadding(16, 16, 16, 0)
        }
        grid.adapter = object : RecyclerView.Adapter<Tile>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = tile(parent)
            override fun getItemCount() = library.size
            override fun onBindViewHolder(h: Tile, position: Int) {
                val v = library[position]
                Thumbs.into(h.image, v.uri)
                h.name.text = Uri.decode(v.displayName)
                val order = chosen.indexOf(v.uri)
                h.mark.visibility = if (order >= 0) View.VISIBLE else View.GONE
                h.mark.text = "${order + 1}"
                h.itemView.alpha = if (order >= 0) 1f else 0.65f
                h.itemView.setOnClickListener {
                    if (!chosen.remove(v.uri)) chosen.add(v.uri)
                    notifyDataSetChanged()
                }
            }
        }
        MaterialAlertDialogBuilder(this).setTitle(R.string.ye_pl_add).setView(grid)
            .setPositiveButton(android.R.string.ok) { _, _ -> list.uris = chosen.toMutableList(); save() }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun itemMenu(position: Int) {
        val uri = list.uris[position]
        val actions = arrayOf(
            getString(R.string.ye_sheet_edit), getString(R.string.ye_pl_earlier),
            getString(R.string.ye_pl_later), getString(R.string.ye_pl_remove_one)
        )
        MaterialAlertDialogBuilder(this).setTitle(name(uri))
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> startActivity(
                        Intent(this, EditorActivity::class.java)
                            .putExtra(EditorActivity.EXTRA_VIDEO_URI, uri)
                            .putExtra(EditorActivity.EXTRA_VIDEO_NAME, name(uri))
                    )
                    1 -> move(position, position - 1)
                    2 -> move(position, position + 1)
                    3 -> { list.uris.removeAt(position); save() }
                }
            }
            .show()
    }

    private fun move(from: Int, to: Int) {
        if (to !in list.uris.indices) return
        list.uris.add(to, list.uris.removeAt(from))
        save()
    }

    private fun play() {
        val existing = list.uris.filter { u -> library.any { it.uri == u } }
        if (existing.size < 2) { Toast.makeText(this, R.string.ye_pl_need_two, Toast.LENGTH_LONG).show(); return }
        Playlist.start(this, existing, list.minutes, list.shuffle)
        startActivity(
            Intent(this, GalleryActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("apply_uri", if (list.shuffle) existing.random() else existing.first())
        )
    }

    private class Tile(v: View) : RecyclerView.ViewHolder(v) {
        val image: ImageView = v.findViewById(R.id.tile_image)
        val name: TextView = v.findViewById(R.id.tile_name)
        val mark: TextView = v.findViewById(R.id.tile_mark)
    }

    private fun tile(parent: ViewGroup) = Tile(LayoutInflater.from(parent.context).inflate(R.layout.item_pl_tile, parent, false))

    private inner class TileAdapter : RecyclerView.Adapter<Tile>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = tile(parent)
        override fun getItemCount() = if (index in lists.indices) list.uris.size else 0
        override fun onBindViewHolder(h: Tile, position: Int) {
            val uri = list.uris[position]
            Thumbs.into(h.image, uri)
            h.name.text = name(uri)
            h.mark.visibility = View.VISIBLE
            h.mark.text = "${position + 1}"
            h.itemView.alpha = 1f
            h.itemView.setOnClickListener { itemMenu(h.bindingAdapterPosition) }
        }
    }

    companion object {
        const val EXTRA_INDEX = "index"
        const val EXTRA_PLAY = "play"
    }
}
