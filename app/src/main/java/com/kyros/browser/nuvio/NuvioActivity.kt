package com.kyros.browser.nuvio

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.kyros.browser.R
import java.util.concurrent.Executors

/**
 * Clean, lightweight Nuvio TV streaming hub built inside Kyros Browser.
 * Uses the open Stremio Addon Protocol (Cinemeta catalog preloaded; bring-your-own HTTPS stream addons).
 */
class NuvioActivity : AppCompatActivity() {

    private enum class Section { MOVIES, SERIES, CONTINUE, WATCHLIST }

    private lateinit var store: NuvioStore
    private val client = NuvioAddonClient()
    private val ioExecutor = Executors.newCachedThreadPool()

    private lateinit var grid: RecyclerView
    private lateinit var emptyState: View
    private lateinit var loadingBar: ProgressBar
    private lateinit var tvStatus: TextView
    private lateinit var etSearch: EditText
    private lateinit var tabMovies: TextView
    private lateinit var tabSeries: TextView
    private lateinit var tabContinue: TextView
    private lateinit var tabWatchlist: TextView

    private var currentSection = Section.MOVIES
    private var currentQuery: String? = null
    private val displayedItems = mutableListOf<NuvioMetaItem>()
    private val watchLookup = mutableMapOf<String, NuvioWatchEntry>()
    private lateinit var adapter: PosterAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_nuvio)

        store = NuvioStore(this)
        grid = findViewById(R.id.nuvioGrid)
        emptyState = findViewById(R.id.nuvioEmptyState)
        loadingBar = findViewById(R.id.nuvioLoading)
        tvStatus = findViewById(R.id.tvNuvioStatus)
        etSearch = findViewById(R.id.etNuvioSearch)
        tabMovies = findViewById(R.id.tabMovies)
        tabSeries = findViewById(R.id.tabSeries)
        tabContinue = findViewById(R.id.tabContinue)
        tabWatchlist = findViewById(R.id.tabWatchlist)

        adapter = PosterAdapter(displayedItems) { item ->
            openDetailDialog(item)
        }
        val widthDp = resources.configuration.screenWidthDp
        val spanCount = when {
            widthDp < 520 -> 2
            widthDp < 840 -> 3
            else -> 5
        }
        grid.layoutManager = GridLayoutManager(this, spanCount)
        grid.setHasFixedSize(true)
        grid.setItemViewCacheSize(20)
        grid.adapter = adapter

        findViewById<View>(R.id.btnNuvioBack).setOnClickListener { finish() }
        findViewById<View>(R.id.btnNuvioAddons).setOnClickListener { showAddonsDialog() }

        tabMovies.setOnClickListener { switchSection(Section.MOVIES) }
        tabSeries.setOnClickListener { switchSection(Section.SERIES) }
        tabContinue.setOnClickListener { switchSection(Section.CONTINUE) }
        tabWatchlist.setOnClickListener { switchSection(Section.WATCHLIST) }

        etSearch.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                val q = v.text.toString().trim()
                currentQuery = q.ifBlank { null }
                val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.hideSoftInputFromWindow(v.windowToken, 0)
                if (currentSection == Section.CONTINUE || currentSection == Section.WATCHLIST) {
                    currentSection = Section.MOVIES
                }
                updateTabsUi()
                loadActiveSection()
                true
            } else false
        }

        updateTabsUi()
        loadActiveSection()
    }

    override fun onResume() {
        super.onResume()
        if (currentSection == Section.CONTINUE || currentSection == Section.WATCHLIST) {
            loadActiveSection()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        ioExecutor.shutdownNow()
    }

    private fun switchSection(sec: Section) {
        currentSection = sec
        currentQuery = null
        etSearch.setText("")
        updateTabsUi()
        loadActiveSection()
    }

    private fun updateTabsUi() {
        tabMovies.isSelected = currentSection == Section.MOVIES
        tabSeries.isSelected = currentSection == Section.SERIES
        tabContinue.isSelected = currentSection == Section.CONTINUE
        tabWatchlist.isSelected = currentSection == Section.WATCHLIST
    }

    private fun loadActiveSection() {
        when (currentSection) {
            Section.CONTINUE -> {
                val history = store.loadWatchHistory()
                watchLookup.clear()
                history.forEach { watchLookup[it.id] = it }
                val items = history.map {
                    NuvioMetaItem(
                        id = it.id,
                        type = it.type,
                        title = it.title,
                        posterUrl = it.posterUrl,
                        releaseInfo = it.episodeLabel.ifBlank { "Resume" }
                    )
                }
                showItems(items, "Nothing in Continue Watching yet")
            }
            Section.WATCHLIST -> {
                val saved = store.loadWatchlist()
                showItems(saved, "Your Watchlist is empty")
            }
            Section.MOVIES, Section.SERIES -> {
                val type = if (currentSection == Section.SERIES) "series" else "movie"
                val query = currentQuery
                showLoading(if (query != null) "Searching \"$query\"…" else "Loading $type catalog…")
                val addons = store.loadAddons().filter {
                    it.enabled && (it.resources.isEmpty() || it.resources.contains("catalog"))
                }
                ioExecutor.execute {
                    val collected = mutableListOf<NuvioMetaItem>()
                    val seen = hashSetOf<String>()
                    for (addon in addons) {
                        val list = client.fetchCatalog(addon, type, "top", query)
                        for (item in list) {
                            if (seen.add(item.id)) collected.add(item)
                        }
                        if (collected.size >= 30) break
                    }
                    runOnUiThread {
                        showItems(collected, "No titles found. Check your network or Addons.")
                    }
                }
            }
        }
    }

    private fun showLoading(msg: String) {
        emptyState.visibility = View.VISIBLE
        loadingBar.visibility = View.VISIBLE
        tvStatus.text = msg
        displayedItems.clear()
        adapter.notifyDataSetChanged()
    }

    private fun showItems(items: List<NuvioMetaItem>, emptyMessage: String) {
        loadingBar.visibility = View.GONE
        displayedItems.clear()
        displayedItems.addAll(items)
        adapter.notifyDataSetChanged()
        if (items.isEmpty()) {
            emptyState.visibility = View.VISIBLE
            tvStatus.text = emptyMessage
        } else {
            emptyState.visibility = View.GONE
        }
    }

    private fun openDetailDialog(baseItem: NuvioMetaItem) {
        val view = layoutInflater.inflate(R.layout.dialog_nuvio_detail, null)
        val dialog = AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setView(view)
            .create()
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val ivPoster = view.findViewById<ImageView>(R.id.ivDetailPoster)
        val tvTitle = view.findViewById<TextView>(R.id.tvDetailTitle)
        val tvMeta = view.findViewById<TextView>(R.id.tvDetailMeta)
        val tvSyn = view.findViewById<TextView>(R.id.tvDetailSynopsis)
        val btnStreams = view.findViewById<TextView>(R.id.btnDetailStreams)
        val btnEpisode = view.findViewById<TextView>(R.id.btnDetailEpisode)
        val btnWatchlist = view.findViewById<TextView>(R.id.btnDetailWatchlist)
        val streamsBox = view.findViewById<LinearLayout>(R.id.streamsContainer)
        val tvStreamsHeader = view.findViewById<TextView>(R.id.tvStreamsHeader)

        var fullItem = baseItem
        var selectedEpisode: NuvioEpisode? = null

        val renderHeader = {
            NuvioImageLoader.load(fullItem.posterUrl, ivPoster, R.drawable.ic_video)
            tvTitle.text = fullItem.title
            val parts = listOfNotNull(
                fullItem.releaseInfo.takeIf { it.isNotBlank() },
                fullItem.imdbRating.takeIf { it.isNotBlank() }?.let { "IMDb $it" },
                fullItem.genres.take(2).joinToString(" · ").takeIf { it.isNotBlank() }
            )
            tvMeta.text = parts.joinToString("  ·  ")
            tvSyn.text = fullItem.description.ifBlank { "Fetching details…" }
            btnWatchlist.text = if (store.isInWatchlist(fullItem.id)) "In Watchlist" else "+ Watchlist"
            if (fullItem.episodes.isNotEmpty()) {
                if (selectedEpisode == null) selectedEpisode = fullItem.episodes.first()
                btnEpisode.visibility = View.VISIBLE
                btnEpisode.text = "S${selectedEpisode!!.season} · E${selectedEpisode!!.episode}"
            } else {
                btnEpisode.visibility = View.GONE
            }
        }
        renderHeader()

        // If user came from Continue Watching, offer instant resume button at top
        watchLookup[baseItem.id]?.let { saved ->
            if (saved.streamUrl.startsWith("https://", true)) {
                val resumeRow = createStreamRow(
                    NuvioStream(
                        addonName = "Resume",
                        title = saved.episodeLabel.ifBlank { "Continue from saved position" },
                        url = saved.streamUrl,
                        qualityTag = "RESUME"
                    )
                ) {
                    dialog.dismiss()
                    startActivity(
                        NuvioPlayerActivity.createIntent(
                            this,
                            fullItem.id,
                            fullItem.type,
                            fullItem.title,
                            fullItem.posterUrl,
                            saved.streamUrl,
                            saved.episodeId,
                            saved.episodeLabel,
                            saved.positionMs
                        )
                    )
                }
                streamsBox.addView(resumeRow)
            }
        }

        // Load full metadata (synopsis + episodes) in background
        ioExecutor.execute {
            val addons = store.loadAddons().filter { it.enabled }
            var fetched: NuvioMetaItem? = null
            for (a in addons) {
                fetched = client.fetchMeta(a, baseItem.type, baseItem.id)
                if (fetched != null) break
            }
            if (fetched != null) {
                runOnUiThread {
                    fullItem = fetched
                    renderHeader()
                }
            }
        }

        btnWatchlist.setOnClickListener {
            store.toggleWatchlist(fullItem)
            renderHeader()
        }

        btnEpisode.setOnClickListener {
            val eps = fullItem.episodes
            if (eps.isEmpty()) return@setOnClickListener
            val labels = eps.map { "S${it.season}E${it.episode} — ${it.title}" }.toTypedArray()
            val curIdx = eps.indexOf(selectedEpisode).coerceAtLeast(0)
            AlertDialog.Builder(this, R.style.KyrosDialogTheme)
                .setTitle("Select Episode")
                .setSingleChoiceItems(labels, curIdx) { d, which ->
                    selectedEpisode = eps[which]
                    renderHeader()
                    d.dismiss()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        btnStreams.setOnClickListener {
            val ep = selectedEpisode
            val streamId = ep?.id ?: fullItem.id
            val epLabel = ep?.let { "S${it.season} · E${it.episode}" } ?: ""
            tvStreamsHeader.text = "QUERYING ADDONS…"
            streamsBox.removeAllViews()
            ioExecutor.execute {
                val streams = client.fetchStreamsFromAllAddons(store.loadAddons(), fullItem.type, streamId)
                runOnUiThread {
                    streamsBox.removeAllViews()
                    if (streams.isEmpty()) {
                        tvStreamsHeader.text = "NO STREAMS FOUND"
                        val hint = TextView(this).apply {
                            text = "No stream addon returned links. Tap 'Addons' in Nuvio to install a Stremio-compatible stream addon."
                            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                            textSize = 12.5f
                            setPadding(dp(8), dp(12), dp(8), dp(12))
                        }
                        streamsBox.addView(hint)
                    } else {
                        tvStreamsHeader.text = "STREAMS  (${streams.size})"
                        streams.forEach { st ->
                            streamsBox.addView(createStreamRow(st) {
                                dialog.dismiss()
                                if (st.url.isNotBlank()) {
                                    startActivity(
                                        NuvioPlayerActivity.createIntent(
                                            this,
                                            fullItem.id,
                                            fullItem.type,
                                            fullItem.title,
                                            fullItem.posterUrl,
                                            st.url,
                                            streamId,
                                            epLabel
                                        )
                                    )
                                } else if (st.externalUrl.startsWith("https://", true)) {
                                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(st.externalUrl)))
                                }
                            })
                        }
                    }
                }
            }
        }

        dialog.show()
    }

    private fun createStreamRow(stream: NuvioStream, onClick: () -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            background = ContextCompat.getDrawable(context, R.drawable.bg_shields_row)
            isFocusable = true
            isClickable = true
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(4) }
        }
        val badge = TextView(this).apply {
            text = stream.qualityTag.ifBlank { "HD" }
            setTextColor(ContextCompat.getColor(context, R.color.accent_ice))
            background = ContextCompat.getDrawable(context, R.drawable.bg_pill_subtle)
            textSize = 10.5f
            setPadding(dp(9), dp(4), dp(9), dp(4))
        }
        val stack = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = dp(12)
            }
            addView(TextView(context).apply {
                text = stream.addonName
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                textSize = 13f
            })
            addView(TextView(context).apply {
                text = stream.title
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                textSize = 11.5f
            })
        }
        row.addView(badge)
        row.addView(stack)
        row.setOnClickListener { onClick() }
        return row
    }

    private fun showAddonsDialog() {
        val addons = store.loadAddons()
        val labels = addons.map { a ->
            val state = if (a.enabled) "ON" else "OFF"
            "[${state}] ${a.name} — ${a.baseUrl}"
        }.toTypedArray()

        AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setTitle("Nuvio Addons (${addons.size})")
            .setItems(labels) { _, which ->
                val target = addons[which]
                AlertDialog.Builder(this, R.style.KyrosDialogTheme)
                    .setTitle(target.name)
                    .setMessage("${target.description}\n\n${target.baseUrl}")
                    .setPositiveButton(if (target.enabled) "Disable" else "Enable") { _, _ ->
                        addons[which] = target.copy(enabled = !target.enabled)
                        store.saveAddons(addons)
                        loadActiveSection()
                    }
                    .setNeutralButton("Remove") { _, _ ->
                        if (addons.size <= 1) {
                            Toast.makeText(this, "Keep at least one catalog addon", Toast.LENGTH_SHORT).show()
                        } else {
                            addons.removeAt(which)
                            store.saveAddons(addons)
                            loadActiveSection()
                        }
                    }
                    .setNegativeButton("Close", null)
                    .show()
            }
            .setPositiveButton("+ Install Addon") { _, _ -> showInstallAddonDialog() }
            .setNeutralButton("Cloud Debrid") { _, _ -> showDebridConfigDialog() }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showDebridConfigDialog() {
        val providers = DebridProvider.values()
        val labels = providers.map { it.label }.toTypedArray()
        val cur = providers.indexOf(store.debridProvider).coerceAtLeast(0)
        AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setTitle("Cloud Debrid (No-Torrent Streaming)")
            .setSingleChoiceItems(labels, cur) { d, which ->
                val chosen = providers[which]
                store.debridProvider = chosen
                d.dismiss()
                if (chosen != DebridProvider.NONE) {
                    val keyIn = EditText(this).apply {
                        hint = "Paste ${chosen.label} API key / token"
                        setText(store.debridApiKey)
                        setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                        setHintTextColor(ContextCompat.getColor(context, R.color.text_muted))
                        setPadding(dp(18), dp(14), dp(18), dp(14))
                    }
                    AlertDialog.Builder(this, R.style.KyrosDialogTheme)
                        .setTitle("${chosen.label} API Token")
                        .setMessage("Encrypted locally via Android Keystore. Pulls instant HTTPS video streams from cloud cache with zero P2P torrenting on your TV.")
                        .setView(keyIn)
                        .setPositiveButton("Save") { _, _ ->
                            store.debridApiKey = keyIn.text.toString()
                            Toast.makeText(this, "${chosen.label} saved", Toast.LENGTH_SHORT).show()
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                } else {
                    store.debridApiKey = ""
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showInstallAddonDialog() {
        val input = EditText(this).apply {
            hint = "https://addon.example/manifest.json"
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            setHintTextColor(ContextCompat.getColor(context, R.color.text_muted))
            setPadding(dp(18), dp(14), dp(18), dp(14))
        }
        AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setTitle("Install Stremio-Compatible Addon")
            .setMessage("Paste any HTTPS addon manifest URL. Kyros keeps zero built-in piracy sources — bring your own sources.")
            .setView(input)
            .setPositiveButton("Install") { _, _ ->
                val raw = input.text.toString().trim()
                if (raw.isEmpty()) return@setPositiveButton
                Toast.makeText(this, "Fetching addon manifest…", Toast.LENGTH_SHORT).show()
                ioExecutor.execute {
                    val res = client.fetchManifest(raw)
                    runOnUiThread {
                        if (res.isSuccess) {
                            val addon = res.getOrThrow()
                            val list = store.loadAddons()
                            list.removeAll { it.id == addon.id || it.baseUrl == addon.baseUrl }
                            list.add(addon)
                            store.saveAddons(list)
                            Toast.makeText(this, "Installed ${addon.name}", Toast.LENGTH_SHORT).show()
                            loadActiveSection()
                        } else {
                            Toast.makeText(
                                this,
                                "Addon error: ${res.exceptionOrNull()?.message}",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private class PosterAdapter(
        private val items: List<NuvioMetaItem>,
        private val onSelect: (NuvioMetaItem) -> Unit
    ) : RecyclerView.Adapter<PosterAdapter.Holder>() {

        class Holder(v: View) : RecyclerView.ViewHolder(v) {
            val poster: ImageView = v.findViewById(R.id.ivPoster)
            val rating: TextView = v.findViewById(R.id.tvPosterRating)
            val title: TextView = v.findViewById(R.id.tvPosterTitle)
            val sub: TextView = v.findViewById(R.id.tvPosterSubtitle)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_nuvio_poster, parent, false)
            v.setOnFocusChangeListener { view, hasFocus ->
                view.animate()
                    .scaleX(if (hasFocus) 1.045f else 1f)
                    .scaleY(if (hasFocus) 1.045f else 1f)
                    .setDuration(130L)
                    .start()
            }
            return Holder(v)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = items[position]
            holder.title.text = item.title
            holder.sub.text = item.releaseInfo.ifBlank { item.type.replaceFirstChar { it.uppercase() } }
            if (item.imdbRating.isNotBlank()) {
                holder.rating.visibility = View.VISIBLE
                holder.rating.text = item.imdbRating
            } else {
                holder.rating.visibility = View.GONE
            }
            NuvioImageLoader.load(item.posterUrl, holder.poster, R.drawable.ic_video)
            holder.itemView.setOnClickListener { onSelect(item) }
        }
    }
}
