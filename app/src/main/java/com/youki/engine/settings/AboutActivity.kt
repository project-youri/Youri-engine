package com.youki.engine.settings

import android.os.Bundle
import com.google.android.material.appbar.MaterialToolbar
import com.youki.engine.R
import com.youki.engine.activities.BaseActivity

/** Hosts [AboutFragment] under a toolbar. */
class AboutActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_about)
        findViewById<MaterialToolbar>(R.id.about_toolbar).setNavigationOnClickListener { finish() }
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(R.id.about_container, AboutFragment())
                .commit()
        }
    }
}
