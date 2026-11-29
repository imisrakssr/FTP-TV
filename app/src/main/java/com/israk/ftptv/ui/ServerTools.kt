package com.israk.ftptv.ui

import android.app.Activity
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Toast
import com.israk.ftptv.FtpTvApp
import com.israk.ftptv.data.Category
import com.israk.ftptv.data.Channel
import com.israk.ftptv.data.StreamRef

/**
 * Hold OK on a server in the server menu: move that stream to another channel, or make a new channel for it.
 * Saved in the app's storage, so it stays after restarts and channel-list refreshes.
 */
object ServerTools {

    fun actions(act: Activity, ref: StreamRef, from: Channel, onDone: () -> Unit) {
        val repo = FtpTvApp.instance.repo
        act.choose(repo.sourceTitle(ref.sourceId) + " — in ${from.name}", listOf("↪  Move to channel…", "＋  Create new channel…")) { i ->
            if (i == 0) pickChannel(act, ref, from, onDone) else createChannel(act, ref, from, onDone)
        }
    }

    /** Searchable list of every channel: type to filter (optional), ▲▼ + OK to pick. */
    private fun pickChannel(act: Activity, ref: StreamRef, from: Channel, onDone: () -> Unit) {
        val repo = FtpTvApp.instance.repo
        val numbers = repo.channels.value.associate { it.id to it.number }
        val all = repo.infos().withIndex().filter { it.value.id != from.id }
            .map { (i, info) -> info.id to "${numbers[info.id] ?: (i + 1)}   ${info.name}   · ${info.categories.joinToString { it.label }}" }
        var shown = all

        val search = EditText(act).apply {
            hint = "Search channel…"
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_DONE
        }
        val adapter = ArrayAdapter(act, android.R.layout.simple_list_item_1, all.map { it.second }.toMutableList())
        val list = ListView(act).apply {
            this.adapter = adapter
            isFocusable = true
            itemsCanFocus = false
            choiceMode = ListView.CHOICE_MODE_NONE
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString()?.trim().orEmpty()
                shown = if (q.isEmpty()) all else all.filter { it.second.contains(q, ignoreCase = true) }
                adapter.clear(); adapter.addAll(shown.map { it.second }); adapter.notifyDataSetChanged()
            }
        })
        val box = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(act.dp(20), act.dp(8), act.dp(20), 0)
            addView(search, lp(MATCH, WRAP))
            addView(list, lp(MATCH, act.dp(320)).apply { topMargin = act.dp(8) })
        }
        val d = act.dialog().setTitle("Move ${FtpTvApp.instance.repo.sourceTitle(ref.sourceId)} to…").setView(box)
            .setNegativeButton("Cancel", null).create()
        list.setOnItemClickListener { _, _, pos, _ ->
            val target = shown.getOrNull(pos) ?: return@setOnItemClickListener
            repo.reassign(ref, target.first)
            d.dismiss()
            Toast.makeText(act, "Moved to ${target.second.substringAfter("   ").substringBefore("   ·")}", Toast.LENGTH_SHORT).show()
            onDone()
        }
        d.show()
        list.requestFocus() // D-pad starts in the list; ▲ from the top row reaches the search box
    }

    /** Name + category, then Save: the new channel shows in All channels and in that category. */
    private fun createChannel(act: Activity, ref: StreamRef, from: Channel, onDone: () -> Unit) {
        val repo = FtpTvApp.instance.repo
        val name = EditText(act).apply {
            hint = "Channel name"
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            imeOptions = EditorInfo.IME_ACTION_NEXT
        }
        val group = RadioGroup(act).apply { orientation = RadioGroup.VERTICAL }
        Category.entries.forEachIndexed { i, c ->
            group.addView(RadioButton(act).apply { id = View.generateViewId(); text = c.label; textSize = 16f; tag = c; isChecked = c in from.info.categories && group.checkedRadioButtonId == -1 })
        }
        if (group.checkedRadioButtonId == -1) (group.getChildAt(0) as RadioButton).isChecked = true
        val box = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(act.dp(20), act.dp(8), act.dp(20), 0)
            addView(name, lp(MATCH, WRAP))
            addView(act.label("Category", 14f, C.DIM).apply { gravity = Gravity.START }, lp(MATCH, WRAP).apply { topMargin = act.dp(14); bottomMargin = act.dp(4) })
            addView(group, lp(MATCH, WRAP))
        }
        val scroll = ScrollView(act).apply { addView(box) }
        val d = act.dialog().setTitle("New channel for ${repo.sourceTitle(ref.sourceId)}").setView(scroll)
            .setPositiveButton("Save", null) // set below so an empty name doesn't close the form
            .setNegativeButton("Cancel", null).create()
        d.setOnShowListener {
            d.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val n = name.text.toString().trim()
                if (n.isEmpty()) { name.error = "Enter a name"; name.requestFocus(); return@setOnClickListener }
                val cat = group.findViewById<RadioButton>(group.checkedRadioButtonId)?.tag as? Category ?: Category.ENTERTAINMENT
                repo.createChannelFor(ref, n, cat)
                d.dismiss()
                Toast.makeText(act, "“$n” created in ${cat.label}", Toast.LENGTH_SHORT).show()
                onDone()
            }
        }
        d.show()
        name.requestFocus()
    }
}
