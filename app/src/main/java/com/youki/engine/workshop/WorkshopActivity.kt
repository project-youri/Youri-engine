package com.youki.engine.workshop

import android.content.Intent
import android.os.Bundle
import com.google.android.material.appbar.MaterialToolbar
import com.youki.engine.R
import com.youki.engine.activities.BaseActivity
import com.youki.engine.activities.WorkshopSourcesActivity

/** Hosts [WorkshopFragment] as a standalone screen opened from the main toolbar. */
class WorkshopActivity : BaseActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_workshop)
        com.youki.engine.utils.MainNav.attach(this, com.youki.engine.utils.MainNav.Tab.WORKSHOP)

        findViewById<MaterialToolbar>(R.id.workshop_toolbar).apply {
            setNavigationOnClickListener { finish() }
            inflateMenu(R.menu.menu_workshop)
            setOnMenuItemClickListener {
                if (it.itemId == R.id.action_manage_sources) {
                    startActivity(Intent(this@WorkshopActivity, WorkshopSourcesActivity::class.java))
                    true
                } else false
            }
        }

        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(R.id.workshop_container, WorkshopFragment())
                .commit()
        }
    }
}
