package com.yichao.evilgodxu.screens.metadata

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.yichao.evilgodxu.R
import com.yichao.evilgodxu.data.music.analysis.REPLAY_GAIN_REFERENCE_LUFS
import com.yichao.evilgodxu.data.music.analysis.ReplayGainAnalyzer
import com.yichao.evilgodxu.data.music.api.enrichTrackDetail
import com.yichao.evilgodxu.data.music.api.parseReadingBlock
import com.yichao.evilgodxu.data.music.api.readingEditorDraft
import com.yichao.evilgodxu.data.music.api.reconcileReading
import com.yichao.evilgodxu.data.music.metadata.CoverExporter
import com.yichao.evilgodxu.data.music.metadata.CoverUpdate
import com.yichao.evilgodxu.data.music.metadata.MusicMetadataCache
import com.yichao.evilgodxu.data.music.metadata.METADATA_FILL_DETAIL_WAIT_MS
import com.yichao.evilgodxu.data.music.metadata.TagField
import com.yichao.evilgodxu.data.music.metadata.TrackMetadataEditor
import com.yichao.evilgodxu.data.music.metadata.TrackTagFields
import com.yichao.evilgodxu.data.music.metadata.fillPlan
import com.yichao.evilgodxu.data.music.metadata.formatReplayGainDb
import com.yichao.evilgodxu.data.music.metadata.formatReplayGainPeak
import com.yichao.evilgodxu.data.music.metadata.formatReplayGainReferenceLoudness
import com.yichao.evilgodxu.data.music.model.LyricLine
import com.yichao.evilgodxu.data.music.model.MusicSearchSource
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.music.model.NeteaseSongSearchResult
import com.yichao.evilgodxu.data.music.panel.applyCoverCandidate
import com.yichao.evilgodxu.data.music.panel.searchCoverCandidates
import com.yichao.evilgodxu.data.music.panel.searchMetadataCandidates
import com.yichao.evilgodxu.data.music.playback.state.MusicPlaybackState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

// 输入停顿 600ms 后合并落盘，避免反复重写音频
private const val AUTO_SAVE_DEBOUNCE_MS = 600L

// 同专辑封面候选上限：横向缩略图一屏可见即可
private const val SAME_ALBUM_COVER_LIMIT = 5

// 同专辑扫描上限：挡住专辑名判等过宽
private const val SAME_ALBUM_SCAN_LIMIT = 60

/** 元数据编辑页状态：读标签回填，改动自动写回音频 */
class MetadataViewModel(
    application: Application,
    private val playbackState: MusicPlaybackState,
    private val trackId: Long,
) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(MetadataUiState(trackId = trackId))
    val uiState: StateFlow<MetadataUiState> = _uiState.asStateFlow()

    // 待落盘改动与在写批次：由保存状态机维护
    private val saveState = MetadataSaveState()
    private var saveJob: Job? = null
    // 写入互斥：同一时刻只允许一遍重写
    private val writeMutex = Mutex()

    init {
        // 首次读取兜底：预览、测试单独构造时也有状态
        reload()
    }

    /** 重读回填表单；读取时置 loading */
    fun reload() {
        val target = findTrack()
        if (target == null || !target.isLocalAudioSource) {
            // 在线流无本地文件，表单不可编辑
            _uiState.update { it.copy(loading = false, editable = false) }
            return
        }
        // 曲目可能已被整体替换，重置快照与待写状态
        resetEditingState()
        _uiState.update {
            it.copy(
                loading = true,
                editable = true,
                message = null,
                editing = null,
                lyricLineDraft = null,
                lyricsWholeMode = false,
                sameAlbumVisible = false,
                sameAlbumLoading = false,
                sameAlbumCovers = emptyList(),
                coverRefreshVisible = false,
                coverRefreshSelectedId = null,
                coverRefreshSaving = false,
                exportingCover = false,
                fillVisible = false,
                fillSelectedId = null,
                fillModeVisible = false,
                fillApplying = false,
                fillOverwrite = false,
                replayGainComputing = false,
                replayGainCalculated = false,
            )
        }
        loadTags(target)
    }

    // 清空编辑中间态
    private fun resetEditingState() {
        saveJob?.cancel()
        saveJob = null
        saveState.reset()
    }

    // 队列与曲库各查一次
    private fun findTrack(): MusicTrack? {
        val playbackState = this.playbackState
        return playbackState.playlist.firstOrNull { it.id == trackId }
            ?: playbackState.libraryTracks.firstOrNull { it.id == trackId }
    }

    private fun loadTags(target: MusicTrack) {
        viewModelScope.launch {
            val context = getApplication<Application>()
            val tags = TrackMetadataEditor.read(context, target)
            val textFields = tags?.fields
            val lyrics = resolveLyrics(target, tags?.lyrics, tags?.lyricsModifiedMs ?: 0L)
            val lines = MusicMetadataCache.parseLyricsText(lyrics)
            // 有文本却解析不出行：格式错，需与无歌词区分
            val lyricsUnparsable = lyrics.isNotBlank() && lines.isEmpty()
            // 初值：读不出标签时回落到曲目内存态
            val initial = TrackTagFields.build {
                TagField.entries.forEach { field ->
                    val value = when (field) {
                        TagField.LYRICS -> lyrics.takeIf { it.isNotBlank() }
                        TagField.TITLE -> textFields?.get(field)?.takeIf { it.isNotBlank() } ?: target.title.takeIf { it.isNotBlank() }
                        TagField.ARTIST -> textFields?.get(field)?.takeIf { it.isNotBlank() } ?: target.artist.takeIf { it.isNotBlank() }
                        TagField.ALBUM -> textFields?.get(field)?.takeIf { it.isNotBlank() } ?: target.albumName.takeIf { it.isNotBlank() }
                        else -> textFields?.get(field)
                    }
                    put(field, value)
                }
            }
            val cover = TrackMetadataEditor.readCover(context, target)
            saveState.setSnapshot(initial)
            _uiState.update {
                it.copy(
                    fields = initial.entries().associate { (field, value) -> field to value },
                    lyricLines = lines,
                    lyricsUnparsable = lyricsUnparsable,
                    coverBytes = cover,
                    loading = false,
                )
            }
        }
    }

    /** 内嵌与缓存取较新的一份；时间不可比时优先内嵌 */
    private suspend fun resolveLyrics(target: MusicTrack, embedded: String?, embeddedMs: Long): String {
        val cachePath = target.lyricCachePath.takeIf { MusicMetadataCache.isValid(getApplication(), it) }
            ?: MusicMetadataCache.findLyrics(getApplication(), target.title, target.artist)
        val cached = cachePath?.let { path ->
            withContext(Dispatchers.IO) { MusicMetadataCache.readLyricsText(getApplication(), path) }
                .takeIf { it.isNotBlank() }
                ?.let { it to MusicMetadataCache.lyricsModifiedMs(getApplication(), path) }
        }
        return when {
            embedded.isNullOrBlank() -> cached?.first.orEmpty()
            cached == null -> embedded
            // 缓存更新时用缓存，否则内嵌优先
            cached.second > embeddedMs && embeddedMs > 0L -> cached.first
            else -> embedded
        }
    }

    // 进入编辑：单行可编辑，切换前先提交草稿
    fun onEditStart(target: MetadataEditTarget) {
        if (_uiState.value.saving || _uiState.value.loading) return
        if (_uiState.value.editing == target) return
        commitLyricDraft()
        // 预填完整增强 LRC（原文不含翻译与读音，时间戳可改）；读音行预填可编辑文本
        val draft = when (target) {
            is MetadataEditTarget.LyricLineAt -> _uiState.value.lyricLines.getOrNull(target.index)
                ?.let { MusicMetadataCache.encodeLyricLine(it, includeTranslation = false, includeReading = false) }
            is MetadataEditTarget.LyricReadingAt -> _uiState.value.lyricLines.getOrNull(target.index)
                ?.let(::readingEditorDraft)
            MetadataEditTarget.LyricsWhole -> MusicMetadataCache.encodeLyrics(_uiState.value.lyricLines)
            else -> null
        }
        _uiState.update { it.copy(editing = target, message = null, lyricLineDraft = draft) }
    }

    // 结束编辑：先提交草稿再收起输入框
    fun onEditEnd() {
        commitLyricDraft()
        _uiState.update { it.copy(editing = null, lyricLineDraft = null) }
    }

    // 字段统一回调
    fun onFieldChange(field: TagField, value: String) {
        _uiState.update { it.copy(fields = it.fields + (field to value), message = null) }
        scheduleFieldSave(field, value)
    }

    // 切换全文模式：只换形态，不弹键盘
    fun onLyricsWholeModeToggle() {
        if (_uiState.value.saving || _uiState.value.loading) return
        commitLyricDraft()
        val wholeMode = !_uiState.value.lyricsWholeMode
        _uiState.update {
            it.copy(lyricsWholeMode = wholeMode, editing = null, lyricLineDraft = null, message = null)
        }
    }

    // 原文行草稿：只暂存，编辑结束再解析提交
    fun onLyricRawChange(raw: String) =
        _uiState.update { it.copy(lyricLineDraft = raw, message = null) }

    // 翻译行改写：留空即清除，去空白只在落盘时做
    fun onLyricTranslationChange(index: Int, text: String) {
        val lines = _uiState.value.lyricLines
        if (index !in lines.indices) return
        if (lines[index].translation == text) return
        val updated = lines.toMutableList().also { it[index] = it[index].copy(translation = text) }
        _uiState.update { it.copy(lyricLines = updated, message = null) }
        scheduleLyricsSave(updated)
    }

    /** 解析增强 LRC；失败保留原词并提示 */
    private fun commitLyricDraft() {
        val draft = _uiState.value.lyricLineDraft ?: return
        val target = _uiState.value.editing ?: return
        val lines = _uiState.value.lyricLines
        // 读音行按 [rd] 语法解析；结果与原来相同（含未修改、全空）不写回
        if (target is MetadataEditTarget.LyricReadingAt) {
            val existing = lines.getOrNull(target.index) ?: return
            val content = parseReadingBlock(existing.text, draft)
            val updatedLine = existing.copy(reading = content.reading, readings = content.readings)
            if (updatedLine == existing) return
            val updated = lines.toMutableList().also { it[target.index] = updatedLine }
            _uiState.update { it.copy(lyricLines = updated) }
            scheduleLyricsSave(updated)
            return
        }
        val parsed = MusicMetadataCache.parseLyricsText(draft)
        if (parsed.isEmpty()) {
            _uiState.update {
                it.copy(messageIsError = true, message = message(R.string.metadata_lyrics_invalid))
            }
            return
        }
        val updated: List<LyricLine> = when (target) {
            is MetadataEditTarget.LyricLineAt -> {
                val existing = lines.getOrNull(target.index) ?: return
                val replaced = parsed.map { line ->
                    val reconciled = reconcileReading(existing, line.text)
                    line.copy(
                        translation = existing.translation,
                        reading = reconciled.reading,
                        readings = reconciled.readings,
                    )
                }
                lines.toMutableList().also {
                    it.removeAt(target.index)
                    it.addAll(target.index, replaced)
                }
            }
            MetadataEditTarget.LyricsWhole -> parsed
            else -> return
        }
        // 文本未变则不写入
        if (updated == lines) return
        _uiState.update { it.copy(lyricLines = updated) }
        scheduleLyricsSave(updated)
    }

    // 封面

    fun onCoverSelected(bytes: ByteArray) {
        saveState.onCoverSelected(bytes)
        _uiState.update {
            it.copy(
                coverBytes = bytes,
                sameAlbumVisible = false,
                message = null,
            )
        }
        // 一次性选择，直接落盘
        scheduleSave()
    }

    fun onCoverRemoved() {
        saveState.onCoverRemoved()
        _uiState.update { it.copy(coverBytes = null, message = null) }
        scheduleSave()
    }

    // 保存当前封面到相册，含未落盘封面
    fun onCoverExport() {
        val state = _uiState.value
        if (state.exportingCover) return
        val bytes = state.coverBytes
        if (bytes == null || bytes.isEmpty()) {
            _uiState.update {
                it.copy(messageIsError = true, message = message(R.string.metadata_cover_none_to_save))
            }
            return
        }
        val target = findTrack() ?: return
        _uiState.update { it.copy(exportingCover = true, message = null) }
        viewModelScope.launch {
            val result = CoverExporter.exportBytes(getApplication(), target, bytes)
            _uiState.update {
                it.copy(
                    exportingCover = false,
                    messageIsError = result != CoverExporter.Result.Saved,
                    message = message(
                        if (result == CoverExporter.Result.Saved) {
                            R.string.metadata_cover_saved
                        } else {
                            R.string.metadata_cover_save_failed
                        },
                    ),
                )
            }
        }
    }

    // 打开即读取候选
    fun onSameAlbumCoversRequest() {
        if (_uiState.value.sameAlbumLoading) return
        _uiState.update { it.copy(sameAlbumVisible = true, sameAlbumLoading = true, sameAlbumCovers = emptyList(), message = null) }
        viewModelScope.launch {
            val target = findTrack()
            val covers = if (target == null) emptyList() else loadSameAlbumCovers(target)
            _uiState.update {
                it.copy(sameAlbumLoading = false, sameAlbumCovers = covers, sameAlbumVisible = true)
            }
        }
    }

    fun onSameAlbumCoversDismiss() {
        _uiState.update { it.copy(sameAlbumVisible = false, sameAlbumCovers = emptyList(), sameAlbumLoading = false) }
    }

    // 同专辑其它本地封面：按内容去重，取满即停
    private suspend fun loadSameAlbumCovers(target: MusicTrack): List<ByteArray> = withContext(Dispatchers.IO) {
        val album = target.albumName.trim()
        if (album.isEmpty()) return@withContext emptyList()
        val candidates = (playbackState.playlist + playbackState.libraryTracks)
            .filter { it.id != target.id && it.isLocalAudioSource && it.albumName.trim().equals(album, ignoreCase = true) }
            .distinctBy { it.id }
            .take(SAME_ALBUM_SCAN_LIMIT)
        val seen = mutableSetOf<Long>()
        val covers = mutableListOf<ByteArray>()
        for (track in candidates) {
            if (covers.size >= SAME_ALBUM_COVER_LIMIT) break
            val bytes = TrackMetadataEditor.readCover(getApplication(), track) ?: continue
            val key = (bytes.size.toLong() shl 32) or (bytes.contentHashCode().toLong() and 0xffffffffL)
            if (seen.add(key)) covers += bytes
        }
        covers
    }

    // 在线刷新封面

    fun onCoverRefreshOpen() {
        val target = findTrack() ?: return
        _uiState.update { it.copy(coverRefreshVisible = true, coverRefreshSelectedId = null, message = null) }
        viewModelScope.launch {
            searchCoverCandidates(playbackState, target, playbackState.coverRefreshSource)
        }
    }

    fun onCoverRefreshSourceSelected(source: MusicSearchSource) {
        val target = findTrack() ?: return
        if (source == playbackState.coverRefreshSource) return
        playbackState.setCoverRefreshSource(source)
        _uiState.update { it.copy(coverRefreshSelectedId = null) }
        viewModelScope.launch { searchCoverCandidates(playbackState, target, source) }
    }

    fun onCoverRefreshReload() {
        val target = findTrack() ?: return
        _uiState.update { it.copy(coverRefreshSelectedId = null) }
        viewModelScope.launch {
            searchCoverCandidates(playbackState, target, playbackState.coverRefreshSource)
        }
    }

    fun onCoverRefreshCandidateSelected(candidate: NeteaseSongSearchResult) {
        _uiState.update { it.copy(coverRefreshSelectedId = candidate.id) }
    }

    /** 确认在线刷新：写入候选封面并回填；同时作废本地待写封面 */
    fun onCoverRefreshConfirm() {
        val state = _uiState.value
        if (state.coverRefreshSaving) return
        val candidate = playbackState.coverCandidates.firstOrNull { it.id == state.coverRefreshSelectedId } ?: return
        val target = findTrack() ?: return
        _uiState.update { it.copy(coverRefreshSaving = true) }
        viewModelScope.launch {
            val success = applyCoverCandidate(getApplication(), playbackState, target, candidate)
            if (success) {
                saveState.clearPendingCover()
                val cover = TrackMetadataEditor.readCover(getApplication(), target)
                _uiState.update {
                    it.copy(
                        coverRefreshSaving = false,
                        coverRefreshVisible = false,
                        coverRefreshSelectedId = null,
                        coverBytes = cover,
                                messageIsError = false,
                        message = message(R.string.metadata_cover_refresh_done),
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        coverRefreshSaving = false,
                        messageIsError = true,
                        message = message(R.string.metadata_cover_refresh_failed),
                    )
                }
            }
        }
    }

    fun onCoverRefreshCancel() {
        _uiState.update { it.copy(coverRefreshVisible = false, coverRefreshSelectedId = null) }
        playbackState.setCoverCandidates(emptyList())
    }

    // 音量增益自算

    /** 整曲解码算单曲增益、峰值与参考响度；专辑增益不参与。可重复点击重算 */
    fun onReplayGainCompute() {
        val state = _uiState.value
        if (state.replayGainComputing || state.loading || !state.editable) return
        val target = findTrack() ?: return
        _uiState.update { it.copy(replayGainComputing = true, message = null, messageIsError = false) }
        viewModelScope.launch {
            val measurement = ReplayGainAnalyzer.analyze(target)
            if (measurement == null) {
                _uiState.update {
                    it.copy(
                        replayGainComputing = false,
                        messageIsError = true,
                        message = message(R.string.metadata_replay_gain_failed),
                    )
                }
                return@launch
            }
            onFieldChange(TagField.REPLAY_GAIN_TRACK_GAIN, formatReplayGainDb(measurement.gainDb))
            onFieldChange(TagField.REPLAY_GAIN_TRACK_PEAK, formatReplayGainPeak(measurement.peak))
            onFieldChange(
                TagField.REPLAY_GAIN_REFERENCE_LOUDNESS,
                formatReplayGainReferenceLoudness(REPLAY_GAIN_REFERENCE_LUFS),
            )
            _uiState.update {
                it.copy(
                    replayGainComputing = false,
                    replayGainCalculated = true,
                    messageIsError = false,
                    message = message(R.string.metadata_replay_gain_done),
                )
            }
        }
    }

    // 在线补全

    fun onFillOpen() {
        val target = findTrack() ?: return
        _uiState.update { it.copy(fillVisible = true, fillSelectedId = null, message = null) }
        viewModelScope.launch { searchMetadataCandidates(playbackState, target, playbackState.metadataFillSource) }
    }

    fun onFillSourceSelected(source: MusicSearchSource) {
        if (source == playbackState.metadataFillSource) return
        val target = findTrack() ?: return
        playbackState.metadataFillSource = source
        _uiState.update { it.copy(fillSelectedId = null) }
        viewModelScope.launch { searchMetadataCandidates(playbackState, target, source) }
    }

    fun onFillReload() {
        val target = findTrack() ?: return
        _uiState.update { it.copy(fillSelectedId = null) }
        viewModelScope.launch { searchMetadataCandidates(playbackState, target, playbackState.metadataFillSource) }
    }

    fun onFillCandidateSelected(candidate: NeteaseSongSearchResult) {
        _uiState.update { it.copy(fillSelectedId = candidate.id) }
    }

    fun onFillOverwriteChange(overwrite: Boolean) {
        _uiState.update { it.copy(fillOverwrite = overwrite) }
    }

    // 确认候选后进入补全方式对话框，取消可回到候选
    fun onFillConfirm() {
        if (_uiState.value.fillSelectedId == null) return
        _uiState.update { it.copy(fillVisible = false, fillModeVisible = true) }
    }

    fun onFillModeDismiss() {
        _uiState.update { it.copy(fillModeVisible = false, fillVisible = true) }
    }

    /** 填入表单，复用 onFieldChange 落盘 */
    fun onFillApply() {
        val state = _uiState.value
        if (state.fillApplying) return
        val candidate = playbackState.metadataFillCandidates.firstOrNull { it.id == state.fillSelectedId } ?: return
        _uiState.update { it.copy(fillApplying = true) }
        viewModelScope.launch {
            // 音轨号等只在详情接口，落地前补一次
            val detailed = withTimeoutOrNull(METADATA_FILL_DETAIL_WAIT_MS) { enrichTrackDetail(candidate) } ?: candidate
            val plan = fillPlan(state.fields, detailed, state.fillOverwrite)
            if (plan.isEmpty()) {
                _uiState.update {
                    it.copy(
                        fillApplying = false,
                        fillModeVisible = false,
                        fillSelectedId = null,
                        messageIsError = false,
                        message = message(R.string.metadata_fill_nothing),
                    )
                }
                playbackState.metadataFillCandidates = emptyList()
                return@launch
            }
            plan.forEach { (field, value) -> onFieldChange(field, value) }
            _uiState.update {
                it.copy(
                    fillApplying = false,
                    fillModeVisible = false,
                    fillSelectedId = null,
                    messageIsError = false,
                    message = getApplication<Application>()
                        .resources.getQuantityString(R.plurals.metadata_fill_done, plan.size, plan.size),
                )
            }
            playbackState.metadataFillCandidates = emptyList()
        }
    }

    fun onFillCancel() {
        _uiState.update { it.copy(fillVisible = false, fillModeVisible = false, fillSelectedId = null) }
        playbackState.metadataFillCandidates = emptyList()
    }

    // 落盘

    // 字段改动先记入待写集，再安排落盘
    private fun scheduleFieldSave(field: TagField, value: String) {
        saveState.onFieldChanged(field, value)
        if (saveState.hasPending) scheduleSave()
    }

    /** 歌词待写值：改回原词则清除；落盘前统一去空白并丢弃无效读音块 */
    private fun scheduleLyricsSave(lines: List<LyricLine>) {
        saveState.onLyricsChanged(lines)
        if (saveState.hasPending) scheduleSave()
    }

    /** 停顿后合并落盘；只取消未开始的等待，不打断进行中的写入 */
    private fun scheduleSave() {
        if (_uiState.value.loading || !_uiState.value.editable) return
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(AUTO_SAVE_DEBOUNCE_MS)
            flush()
        }
    }

    /** 立即落盘；交 playbackScope 保证写完 */
    fun flushPending() {
        // 先提交未结束的歌词草稿，避免离开时丢失
        commitLyricDraft()
        saveJob?.cancel()
        saveJob = null
        if (!saveState.hasPending) return
        playbackState.playbackScope.launch { flush() }
    }

    /** 整批写回并同步内存态；写入串行且不可取消，避免改动丢失 */
    private suspend fun flush() = withContext(NonCancellable) { writeMutex.withLock { drain() } }

    // 逐轮写入直到待写集为空
    private suspend fun drain() {
        while (true) {
            val batch = saveState.nextBatch() ?: return
            val target = findTrack() ?: run {
                saveState.onBatchDropped()
                return
            }
            val fields = TrackTagFields.build { batch.fields?.forEach { (field, value) -> put(field, value) } }
            _uiState.update { it.copy(saving = true, message = null, messageIsError = false) }
            val success = TrackMetadataEditor.save(
                context = getApplication(),
                track = target,
                fields = fields,
                cover = batch.cover,
            )
            if (!success) {
                // 失败退回待写集，下次再试
                saveState.onBatchFailed(batch)
                _uiState.update {
                    it.copy(saving = false, messageIsError = true, message = message(R.string.metadata_save_failed))
                }
                return
            }
            applyToMemory(
                target = target,
                fields = fields,
                lyrics = batch.fields?.get(TagField.LYRICS),
                coverChanged = batch.cover !is CoverUpdate.Keep,
            )
            // 快照按本批推进，界面后续改动留给下一轮
            saveState.onBatchSucceeded(fields, batch)
            _uiState.update { state ->
                state.copy(
                    saving = false,
                    messageIsError = false,
                    message = message(R.string.metadata_save_done),
                    // 回填本批写过的字段；界面已改动的保留
                    fields = state.fields.mapValues { (field, current) ->
                        val saved = fields[field]
                        if (saved != null && current.trim() == saved) saved else current
                    },
                )
            }
        }
    }

    /** 同步曲目内存态并重建歌词缓存，播放器立即刷新 */
    private suspend fun applyToMemory(
        target: MusicTrack,
        fields: TrackTagFields,
        lyrics: String?,
        coverChanged: Boolean,
    ) {
        val state = playbackState
        var updated = target
        fields[TagField.TITLE]?.let { updated = updated.copy(title = it) }
        fields[TagField.ARTIST]?.let { updated = updated.copy(artist = it) }
        fields[TagField.ALBUM]?.let { updated = updated.copy(albumName = it) }
        if (lyrics != null) {
            // 歌词缓存写盘切到 IO
            val lines = MusicMetadataCache.parseLyricsText(lyrics)
            val path = withContext(Dispatchers.IO) {
                MusicMetadataCache.saveLyrics(getApplication(), updated.title, updated.artist, lines)
            }
            updated = updated.copy(
                lyricLines = lines,
                lyricCachePath = path ?: updated.lyricCachePath,
                lyricFailed = lines.isEmpty(),
            )
        }
        state.updateTrack(updated)
        // 封面变化，作废显示端缓存
        if (coverChanged) state.coverCache.bumpCoverRevision()
    }

    private fun message(resId: Int): String = getApplication<Application>().getString(resId)
}
