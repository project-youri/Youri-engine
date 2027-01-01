package com.youki.engine.livewallpaper.ui.playlists

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.youki.engine.R
import com.youki.engine.activities.BaseActivity
import com.youki.engine.livewallpaper.data.PlaylistDef
import com.youki.engine.livewallpaper.data.PlaylistStore
import com.youki.engine.utils.MainNav

/** The Playlists tab: every list shows its pictures; tap one to open it. */
class PlaylistsActivity : BaseActivity() {

    private var lists = mutableListOf<PlaylistDef>()
    private val adapter = RowAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_playlists)
        MainNav.attach(this, MainNav.Tab.PLAYLISTS)
        findViewById<RecyclerView>(R.id.pl_list).apply {
            layoutManager = LinearLayoutManager(this@PlaylistsActivity)
            adapter = this@PlaylistsActivity.adapter
        }
        findViewById<View>(R.id.pl_new).setOnClickListener {
            val input = EditText(this).apply { hint = getString(R.string.ye_pl_name) }
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.ye_pl_new)
                .setView(input)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    val name = input.text.toString().trim()
                    if (name.isNotEmpty()) {
                        lists.add(PlaylistDef(name))
                        PlaylistStore.save(this, lists)
                        open(lists.lastIndex)
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    override fun onResume() {
        super.onResume()
        lists = PlaylistStore.load(this)
        findViewById<View>(R.id.pl_empty).visibility = if (lists.isEmpty()) View.VISIBLE else View.GONE
        adapter.notifyDataSetChanged()
    }

    private fun open(index: Int) = startActivity(
        Intent(this, PlaylistDetailActivity::class.java).putExtra(PlaylistDetailActivity.EXTRA_INDEX, index)
    )

    private inner class RowAdapter : RecyclerView.Adapter<RowAdapter.Row>() {
        inner class Row(v: View) : RecyclerView.ViewHolder(v) {
            val title: TextView = v.findViewById(R.id.pl_title)
            val sub: TextView = v.findViewById(R.id.pl_sub)
            val play: View = v.findViewById(R.id.pl_play)
            val covers: List<ImageView> = listOf(v.findViewById(R.id.pl_cover1), v.findViewById(R.id.pl_cover2), v.findViewById(R.id.pl_cover3))
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Row(LayoutInflater.from(parent.context).inflate(R.layout.item_playlist, parent, false))

        override fun getItemCount() = lists.size

        override fun onBindViewHolder(h: Row, position: Int) {
            val p = lists[position]
            h.title.text = p.name
            h.sub.text = getString(R.string.ye_pl_items, p.uris.size) + " · " + getString(R.string.ye_pl_every, p.minutes)
            h.covers.forEachIndexed { i, view ->
                val uri = p.uris.getOrNull(i)
                view.visibility = if (uri != null || i == 0) View.VISIBLE else View.GONE
                if (uri != null) Thumbs.into(view, uri) else view.setImageResource(R.drawable.ic_playlist)
            }
            h.play.setOnClickListener {
                startActivity(
                    Intent(this@PlaylistsActivity, PlaylistDetailActivity::class.java)
                        .putExtra(PlaylistDetailActivity.EXTRA_INDEX, h.bindingAdapterPosition)
                        .putExtra(PlaylistDetailActivity.EXTRA_PLAY, true)
                )
            }
            h.itemView.setOnClickListener { open(h.bindingAdapterPosition) }
        }
    }
}
