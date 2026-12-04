package com.maqamstudio.app

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Color
import android.widget.Button
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.Spinner
import android.widget.ScrollView
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.pow
import kotlin.math.roundToInt

class AudioPitchEditorActivity : Activity() {
    private var source: Uri? = null
    private var quarterSteps = 0
    private var gainPercent = 100
    private lateinit var gainAmount: TextView
    private var compressorPercent = 35
    private var reverbPercent = 12
    private var normalizeOutput = true
    private var outputBytes: ByteArray? = null
    private lateinit var status: TextView
    private lateinit var amount: TextView
    private lateinit var waveform: WaveformView
    private lateinit var timeline: SeekBar
    private lateinit var positionLabel: TextView
    private lateinit var analysisLabel: TextView
    private lateinit var currentNoteLabel: TextView
    private lateinit var maqamPhraseLabel: TextView
    private var analyzedFrames: List<AudioFileAnalyzer.NoteFrame> = emptyList()
    private lateinit var analyzeButton: Button
    private val playbackHandler = Handler(Looper.getMainLooper())
    private val playbackTicker = object : Runnable {
        override fun run() {
            val player = sourcePlayer
            if (player != null && player.isPlaying && !timeline.isPressed) {
                val duration = player.duration.coerceAtLeast(1)
                timeline.max = duration
                timeline.progress = player.currentPosition.coerceAtMost(duration)
                positionLabel.text = "${timeLabel(player.currentPosition)} / ${timeLabel(duration)}"
                updateCurrentNote(player.currentPosition)
                waveform.setPlaybackProgress(player.currentPosition.toFloat() / duration)
            }
            playbackHandler.postDelayed(this, 250)
        }
    }
    private lateinit var sourcePreviewButton: Button
    private var sourcePlayer: MediaPlayer? = null
    private lateinit var previewButton: Button
    private lateinit var saveButton: Button
    private var previewPlayer: MediaPlayer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 36, 28, 28)
            setBackgroundColor(0xFF090D16.toInt())
            layoutDirection = LinearLayout.LAYOUT_DIRECTION_RTL
        }
        fun label(value: String, size: Float): TextView = TextView(this).apply {
            text = value; textSize = size; setTextColor(0xFFFFFFFF.toInt())
            setPadding(0, 12, 0, 12)
        }
        root.addView(label("استوديو التسجيل", 24f))
        root.addView(Button(this).apply {
            text = "فتح مسجل الصوت"
            setOnClickListener {
                @Suppress("DEPRECATION")
                startActivityForResult(Intent(this@AudioPitchEditorActivity, AudioRecorderActivity::class.java), 50)
            }
        })
        root.addView(label("محرر طبقة الصوت", 26f))
        root.addView(label("استورد WAV أو MP3 للتحليل والتشغيل؛ معالجة التصدير تدعم WAV PCM 16-bit.", 15f))
        val choose = Button(this).apply {
            text = "اختيار ملف صوت للتحرير (WAV / MP3)"
            setOnClickListener {
                try {
                    val openDocument = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "audio/*"
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                    }
                    @Suppress("DEPRECATION")
                    startActivityForResult(Intent.createChooser(openDocument, "اختيار ملف صوتي"), 51)
                } catch (e: Exception) {
                    Toast.makeText(this@AudioPitchEditorActivity,
                        "تعذر فتح مدير الملفات: ${e.message ?: "لا يوجد تطبيق لاختيار الملفات"}",
                        Toast.LENGTH_LONG).show()
                }
            }
        }
        root.addView(choose)
        sourcePreviewButton = Button(this).apply {
            text = "▶ الاستماع إلى الصوت الأصلي"
            isEnabled = false
            setOnClickListener { playSourcePreview() }
        }
        root.addView(sourcePreviewButton)
        positionLabel = label("00:00 / 00:00", 13f)
        root.addView(positionLabel)
        timeline = SeekBar(this).apply {
            max = 1
            progress = 0
            isEnabled = false
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                    if (fromUser) {
                    positionLabel.text = "${timeLabel(value)} / ${timeLabel(sourcePlayer?.duration ?: 0)}"
                    updateCurrentNote(value)
                    val duration = sourcePlayer?.duration ?: 0
                    waveform.setPlaybackProgress(if (duration > 0) value.toFloat() / duration else 0f)
                }
                }
                override fun onStartTrackingTouch(bar: SeekBar?) {}
                override fun onStopTrackingTouch(bar: SeekBar?) {
                    val target = bar?.progress ?: 0
                    sourcePlayer?.seekTo(target)
                    updateCurrentNote(target)
                    val duration = sourcePlayer?.duration ?: 0
                    waveform.setPlaybackProgress(if (duration > 0) target.toFloat() / duration else 0f)
                }
            })
        }
        root.addView(timeline)
        currentNoteLabel = label("النغمة عند المؤشر: —", 20f)
        root.addView(currentNoteLabel)
        maqamPhraseLabel = label("تحليل الجملة اللحنية: بانتظار التحليل", 14f)
        root.addView(maqamPhraseLabel)
        status = label("لم يتم اختيار ملف", 14f)
        root.addView(status)
        analyzeButton = Button(this).apply {
            text = "تحليل الملف واستخراج النوتات"
            isEnabled = false
            setOnClickListener { analyzeSelectedFile() }
        }
        root.addView(analyzeButton)
        analysisLabel = label("ستظهر هنا النوتات المكتشفة مع توقيتها", 13f)
        root.addView(analysisLabel)
        waveform = WaveformView()
        root.addView(waveform, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 150))

        root.addView(label("تصحيح النغمات الذكي — خريطة التصحيح", 21f))
        root.addView(label("أنشئ أهدافاً نغمية مرتبطة بكل نغمة مكتشفة. هذه المرحلة تعرض الخريطة ولا تطبقها على الصوت بعد.", 13f))
        val correctionModes = listOf("حسب المقام", "حسب لحن متسلسل زمنياً", "حسب مجموعة طبقات")
        val correctionMode = Spinner(this).apply {
            adapter = ArrayAdapter(this@AudioPitchEditorActivity, android.R.layout.simple_spinner_dropdown_item, correctionModes)
        }
        root.addView(correctionMode)
        val maqams = listOf("بيات", "راست", "حجاز", "صبا", "نهاوند", "كرد", "عجم", "سيكاه", "حجازكار", "نكريز")
        val maqamChoice = Spinner(this).apply {
            adapter = ArrayAdapter(this@AudioPitchEditorActivity, android.R.layout.simple_spinner_dropdown_item, maqams)
        }
        root.addView(label("المقام المستهدف", 14f))
        root.addView(maqamChoice)
        val tonicInput = EditText(this).apply {
            setSingleLine(true); setText("0"); setTextColor(Color.WHITE); hint = "درجة الأساس 0–23"
            setHintTextColor(0xFF9AA7B8.toInt())
        }
        root.addView(label("درجة الأساس (خطوات ربع النغمة: 0–23)", 13f))
        root.addView(tonicInput)
        val timedInput = EditText(this).apply {
            setText("0-1:138;1-2:140")
            setTextColor(Color.WHITE); setHintTextColor(0xFF9AA7B8.toInt())
            hint = "بداية-نهاية:قيمة MIDI×2; ..."
        }
        root.addView(label("اللحن المرجعي: ثانية البداية-ثانية النهاية:قيمة النغمة×2", 13f))
        root.addView(timedInput)
        val pitchSetInput = EditText(this).apply {
            setSingleLine(true); setText("0,4,8,10,14,18,22")
            setTextColor(Color.WHITE); setHintTextColor(0xFF9AA7B8.toInt())
            hint = "قيم مسموحة بين 0 و23 مفصولة بفواصل"
        }
        root.addView(label("مجموعة الطبقات المسموحة (0–23)", 13f))
        root.addView(pitchSetInput)
        val correctionStrengthLabel = label("قوة التصحيح: 100٪", 14f)
        root.addView(correctionStrengthLabel)
        var correctionStrength = 100
        root.addView(SeekBar(this).apply {
            max = 100; progress = 100
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                    correctionStrength = value
                    correctionStrengthLabel.text = "قوة التصحيح: " + value + "٪"
                }
                override fun onStartTrackingTouch(bar: SeekBar?) {}
                override fun onStopTrackingTouch(bar: SeekBar?) {}
            })
        })
        val correctionSummary = label("لم تُنشأ خريطة تصحيح بعد.", 13f)
        root.addView(correctionSummary)
        var activePlan: PitchCorrectionPlanner.Plan? = null
        var selectedCorrectionIndex = 0
        var visibleCorrectionIndices: List<Int> = emptyList()
        val eventChoices = Spinner(this).apply {
            adapter = ArrayAdapter(this@AudioPitchEditorActivity, android.R.layout.simple_spinner_dropdown_item, mutableListOf("لا توجد أحداث"))
            isEnabled = false
        }
        root.addView(label("اختيار النغمة المراد تعديل هدفها", 14f))
        root.addView(eventChoices)
        val manualTargetLabel = label("الهدف اليدوي: —", 14f)
        root.addView(manualTargetLabel)
        val manualButtons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val lowerQuarter = Button(this).apply { text = "− ربع نغمة" }
        val raiseQuarter = Button(this).apply { text = "+ ربع نغمة" }
        manualButtons.addView(lowerQuarter, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        manualButtons.addView(raiseQuarter, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(manualButtons)

        fun showCorrectionPlan(plan: PitchCorrectionPlanner.Plan) {
            activePlan = plan
            // Keep the spinner responsive on long recordings while retaining access
            // to events across the complete correction plan.
            val total = plan.corrections.size
            val visibleCount = minOf(total, 250)
            visibleCorrectionIndices = if (visibleCount == total) {
                (0 until total).toList()
            } else if (visibleCount <= 1) {
                listOf(0)
            } else {
                (0 until visibleCount).map { slot ->
                    (slot.toLong() * (total - 1) / (visibleCount - 1)).toInt()
                }.distinct()
            }
            val choices = visibleCorrectionIndices.map { index ->
                val item = plan.corrections[index]
                "%04d  %.2fث  %s  →  %d سنت".format(index + 1, item.timeSeconds, item.sourceNote, item.shiftCents)
            }
            @Suppress("UNCHECKED_CAST")
            val adapter = eventChoices.adapter as ArrayAdapter<String>
            adapter.clear()
            adapter.addAll(if (choices.isEmpty()) listOf("لا توجد نغمات واضحة") else choices)
            adapter.notifyDataSetChanged()
            eventChoices.isEnabled = choices.isNotEmpty()
            selectedCorrectionIndex = selectedCorrectionIndex.coerceIn(0, (total - 1).coerceAtLeast(0))
            val visiblePosition = visibleCorrectionIndices.indexOf(selectedCorrectionIndex).takeIf { it >= 0 } ?: 0
            selectedCorrectionIndex = visibleCorrectionIndices.getOrNull(visiblePosition) ?: 0
            val first = plan.corrections.getOrNull(selectedCorrectionIndex)
            manualTargetLabel.text = first?.let {
                "الهدف: MIDI×2 = ${it.targetQuarterMidi}  •  ${"%.2f".format(it.targetHz)} Hz"
            } ?: "لا توجد نغمات قابلة للتعديل"
            val rows = plan.corrections.take(18).joinToString("\n") {
                it.timeSeconds.toString() + "ث  " + it.sourceNote + " ← " + it.shiftCents +
                    " سنت  •  " + "%.1f".format(it.targetHz) + " Hz"
            }
            correctionSummary.text = "الوضع: " + plan.label + " • أحداث مصححة: " +
                plan.changedNotes + " من " + plan.corrections.size + "\n" + rows +
                if (plan.corrections.size > 18) "\n… وبقية الأحداث محفوظة في الخريطة." else ""
        }
        eventChoices.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                selectedCorrectionIndex = visibleCorrectionIndices.getOrNull(position) ?: position
                val item = activePlan?.corrections?.getOrNull(selectedCorrectionIndex)
                manualTargetLabel.text = item?.let {
                    "الهدف: MIDI×2 = ${it.targetQuarterMidi}  •  ${"%.2f".format(it.targetHz)} Hz"
                } ?: "لا توجد نغمات قابلة للتعديل"
            }
        }
        fun changeSelectedTarget(step: Int) {
            val plan = activePlan ?: run {
                Toast.makeText(this, "أنشئ خريطة التصحيح أولاً", Toast.LENGTH_SHORT).show()
                return
            }
            val item = plan.corrections.getOrNull(selectedCorrectionIndex) ?: return
            val updated = PitchCorrectionPlanner.overrideAtTime(
                plan, item.timeSeconds, item.targetQuarterMidi + step, 0.01
            )
            showCorrectionPlan(updated)
            val visiblePosition = visibleCorrectionIndices.indexOf(selectedCorrectionIndex)
            if (visiblePosition >= 0) eventChoices.setSelection(visiblePosition)
            status.text = "تم تعديل هدف النغمة المحددة في الخريطة فقط؛ الملف الصوتي لم يتغير."
        }
        lowerQuarter.setOnClickListener { changeSelectedTarget(-1) }
        raiseQuarter.setOnClickListener { changeSelectedTarget(1) }

        root.addView(Button(this).apply {
            text = "إنشاء خريطة التصحيح"
            setOnClickListener {
                if (analyzedFrames.isEmpty()) {
                    Toast.makeText(this@AudioPitchEditorActivity, "حلّل الملف أولاً لاستخراج النغمات", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                try {
                    val plan = when (correctionMode.selectedItemPosition) {
                        0 -> PitchCorrectionPlanner.scalePlan(
                            analyzedFrames,
                            maqamChoice.selectedItem.toString(),
                            tonicInput.text.toString().toInt(),
                            correctionStrength
                        )
                        1 -> {
                            val targets = timedInput.text.toString().split(";").filter { it.isNotBlank() }.map { token ->
                                val parts = token.trim().split(":")
                                require(parts.size == 2) { "صيغة اللحن: بداية-نهاية:قيمة النغمة×2" }
                                val range = parts[0].split("-")
                                require(range.size == 2) { "صيغة الزمن غير صحيحة" }
                                PitchCorrectionPlanner.TimedTarget(
                                    range[0].trim().toDouble(),
                                    range[1].trim().toDouble(),
                                    parts[1].trim().toInt()
                                )
                            }
                            PitchCorrectionPlanner.timedMelodyPlan(analyzedFrames, targets, correctionStrength)
                        }
                        else -> {
                            val allowed = pitchSetInput.text.toString().split(",").map { it.trim().toInt() }.toSet()
                            PitchCorrectionPlanner.pitchSetPlan(analyzedFrames, allowed, correctionStrength)
                        }
                    }
                    showCorrectionPlan(plan)
                    status.text = "تم إنشاء الخريطة. اختر حدثاً وعدّل هدفه بربع نغمة؛ الملف الأصلي لم يتغير."
                } catch (e: Exception) {
                    correctionSummary.text = "تعذر إنشاء الخريطة: " + (e.message ?: "تحقق من المدخلات")
                }
            }
        })
        root.addView(correctionSummary)
        amount = label("التغيير: 0 نصف نغمة", 18f)
        root.addView(amount)
        val seek = SeekBar(this).apply {
            max = 48; progress = 24
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, value: Int, user: Boolean) {
                    quarterSteps = value - 24
                    val cents = quarterSteps * 50
                    val sign = if (cents > 0) "+" else ""
                    amount.text = "التغيير: ${sign}${cents} سنت"
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        root.addView(seek)
        gainAmount = label("مستوى الصوت: 100٪", 17f)
        root.addView(gainAmount)
        val gainSeek = SeekBar(this).apply {
            max = 200
            progress = 100
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                    gainPercent = value
                    gainAmount.text = "مستوى الصوت: ${value}٪"
                }
                override fun onStartTrackingTouch(bar: SeekBar?) {}
                override fun onStopTrackingTouch(bar: SeekBar?) {}
            })
        }
        root.addView(gainSeek)
        val compressorLabel = label("ضغط ديناميكي: 35٪", 16f)
        root.addView(compressorLabel)
        val compressorSeek = SeekBar(this).apply {
            max = 100
            progress = compressorPercent
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                    compressorPercent = value
                    compressorLabel.text = "ضغط ديناميكي: ${value}٪"
                }
                override fun onStartTrackingTouch(bar: SeekBar?) {}
                override fun onStopTrackingTouch(bar: SeekBar?) {}
            })
        }
        root.addView(compressorSeek)
        val reverbLabel = label("صدى القاعة (Reverb): 12٪", 16f)
        root.addView(reverbLabel)
        val reverbSeek = SeekBar(this).apply {
            max = 50
            progress = reverbPercent
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                    reverbPercent = value
                    reverbLabel.text = "صدى القاعة (Reverb): ${value}٪"
                }
                override fun onStartTrackingTouch(bar: SeekBar?) {}
                override fun onStopTrackingTouch(bar: SeekBar?) {}
            })
        }
        root.addView(reverbSeek)
        val normalizeCheck = CheckBox(this).apply {
            text = "توحيد مستوى الصوت تلقائياً (Normalize)"
            isChecked = normalizeOutput
            setTextColor(0xFFFFFFFF.toInt())
            setOnCheckedChangeListener { _, checked -> normalizeOutput = checked }
        }
        root.addView(normalizeCheck)
        root.addView(label("المعالجة الحالية تعمل دون إنترنت. تغيير الطبقة هنا بإعادة أخذ العينات ويؤثر في السرعة والمدة؛ الحفاظ على الزمن سيضاف بمحرك مستقل لاحقاً.", 13f))
        val process = Button(this).apply {
            text = "معالجة الصوت"
            setOnClickListener { prepareExport() }
        }
        previewButton = Button(this).apply {
            text = "▶ معاينة الصوت المعدّل"
            isEnabled = false
            setOnClickListener { playProcessedPreview() }
        }
        saveButton = Button(this).apply {
            text = "حفظ النسخة بعد المعاينة"
            isEnabled = false
            setOnClickListener { saveProcessedFile() }
        }
        root.addView(process)
        root.addView(previewButton)
        root.addView(saveButton)
        root.addView(Button(this).apply { text = "رجوع"; setOnClickListener { finish() } })
        val scroll = ScrollView(this).apply { isFillViewport = true; addView(root) }
        setContentView(scroll)
        playbackHandler.post(playbackTicker)
    }

    @Deprecated("Legacy result retained only for the in-app recorder and document export")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        when (requestCode) {
            50 -> data?.data?.let { loadSelectedAudio(it, fromRecorder = true) }
            51 -> {
                val selectedUri = data?.data ?: data?.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
                if (selectedUri == null) {
                    status.text = "لم يتم استلام ملف من مدير الملفات؛ أعد الاختيار."
                    Toast.makeText(this, status.text, Toast.LENGTH_LONG).show()
                } else {
                    try {
                        contentResolver.takePersistableUriPermission(
                            selectedUri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                    } catch (_: Exception) {
                        // Some document providers issue temporary grants only; copy immediately below.
                    }
                    loadSelectedAudio(selectedUri, fromRecorder = false)
                }
            }
            52 -> {
                val uri = data?.data ?: return
                val bytes = outputBytes ?: return
                Thread {
                    try {
                        contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                            ?: throw IllegalStateException("تعذر فتح ملف الحفظ")
                        runOnUiThread {
                            Toast.makeText(this, "تم حفظ الملف المعدّل بصيغة WAV", Toast.LENGTH_LONG).show()
                        }
                    } catch (e: Exception) {
                        runOnUiThread {
                            Toast.makeText(this, e.message ?: "فشل الحفظ", Toast.LENGTH_LONG).show()
                        }
                    }
                }.start()
            }
        }
    }

    private fun loadSelectedAudio(uri: Uri, fromRecorder: Boolean) {
        status.text = "جارٍ استيراد الملف إلى مساحة التطبيق…"
        analyzeButton.isEnabled = false
        Thread {
            var imported: File? = null
            try {
                val mime = contentResolver.getType(uri).orEmpty().lowercase()
                val extension = when {
                    mime.contains("wav") -> "wav"
                    mime.contains("mpeg") || mime.contains("mp3") -> "mp3"
                    mime.contains("ogg") -> "ogg"
                    mime.contains("mp4") || mime.contains("m4a") -> "m4a"
                    mime.contains("aac") -> "aac"
                    else -> "audio"
                }
                imported = File(cacheDir, "maqam_import_${System.currentTimeMillis()}.$extension")
                val input = contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("تعذر فتح الملف المختار")
                input.use { stream ->
                    imported.outputStream().use { output -> stream.copyTo(output) }
                }
                if (imported.length() <= 0L) throw IllegalStateException("الملف الصوتي فارغ")
                val stableUri = Uri.fromFile(imported)
                runOnUiThread {
                    source = stableUri
                    stopSourcePreview()
                    stopProcessedPreview()
                    outputBytes = null
                    previewButton.isEnabled = false
                    saveButton.isEnabled = false
                    sourcePreviewButton.isEnabled = true
                    analyzeButton.isEnabled = true
                    timeline.isEnabled = true
                    timeline.progress = 0
                    positionLabel.text = "00:00 / 00:00"
                    analyzedFrames = emptyList()
                    currentNoteLabel.text = "النغمة عند المؤشر: —"
                    maqamPhraseLabel.text = "تحليل الجملة اللحنية: بانتظار التحليل"
                    waveform.setLevels(FloatArray(0))
                    waveform.setPlaybackProgress(0f)
                    analysisLabel.text = "اضغط «تحليل الملف» لاستخراج النوتات والتوقيت من WAV أو MP3."
                    status.text = if (fromRecorder) "تم تحميل التسجيل وتجهيزه." else "تم استيراد الملف وتجهيزه بنجاح."
                }
            } catch (e: Throwable) {
                try { imported?.delete() } catch (_: Exception) {}
                val reason = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                runOnUiThread {
                    analyzeButton.isEnabled = false
                    status.text = "تعذر استيراد الملف ($reason). جرّب ملفاً صوتياً محلياً بصيغة WAV أو MP3."
                    Toast.makeText(this, status.text, Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun analyzeSelectedFile() {
        val uri = source ?: return
        analyzeButton.isEnabled = false
        status.text = "جارٍ فك ترميز الملف وتحليل النغمات…"
        analysisLabel.text = "يتم استخراج المسار اللحني…"
        Thread {
            try {
                val result = AudioFileAnalyzer.analyze(this, uri)
                runOnUiThread {
                    waveform.setLevels(result.waveform)
                    waveform.setPlaybackProgress(0f)
                    val notes = result.frames
                    analyzedFrames = notes
                    updateCurrentNote(sourcePlayer?.currentPosition ?: timeline.progress)
                    val phrase = MaqamPhraseAnalyzer.analyze(notes)
                    maqamPhraseLabel.text = "المقام المرجّح: ${phrase.name} على ${phrase.tonic} • ثقة ${phrase.confidence}% • ${phrase.noteCount} أحداث نغمية\n${phrase.message}"
                    val summary = if (notes.isEmpty()) "لم تُكتشف نغمات واضحة؛ جرّب تسجيلاً أنقى."
                    else notes.take(24).joinToString("  •  ") {
                        "${timeLabel((it.timeSeconds * 1000).toInt())} ${it.note} ${"%.1f".format(it.hz)}Hz"
                    }
                    analysisLabel.text = "المدة ${timeLabel((result.durationSeconds * 1000).toInt())} • ${notes.size} مقطع نغمي\n$summary"
                    status.text = "اكتمل التحليل الصوتي للملف. النتيجة تعتمد على وضوح اللحن."
                    analyzeButton.isEnabled = true
                }
            } catch (e: Exception) {
                runOnUiThread {
                    status.text = "تعذر تحليل الملف: ${e.message ?: "خطأ غير معروف"}"
                    analyzeButton.isEnabled = true
                }
            }
        }.start()
    }

    private fun updateCurrentNote(milliseconds: Int) {
        if (!::currentNoteLabel.isInitialized || analyzedFrames.isEmpty()) return
        val seconds = milliseconds.coerceAtLeast(0) / 1000.0
        val frame = analyzedFrames.minByOrNull { kotlin.math.abs(it.timeSeconds - seconds) }
        currentNoteLabel.text = if (frame == null || kotlin.math.abs(frame.timeSeconds - seconds) > 1.2) {
            "النغمة عند المؤشر: لا توجد نغمة واضحة"
        } else {
            "${frame.note}  •  ${"%.1f".format(frame.hz)} Hz  •  ${frame.cents} سنت"
        }
    }

    private fun prepareExport() {
        val input = source
        if (input == null) {
            Toast.makeText(this, "اختر ملف WAV أولاً", Toast.LENGTH_SHORT).show()
            return
        }
        status.text = "جارٍ تحليل ومعالجة الملف…"
        Thread {
            try {
                val raw = if (input.scheme == "file") {
                    File(input.path!!).readBytes()
                } else {
                    contentResolver.openInputStream(input)?.use { it.readBytes() }
                        ?: throw IllegalStateException("تعذر قراءة الملف")
                }
                val processed = WavPitch.process(raw, quarterSteps, gainPercent, compressorPercent, reverbPercent, normalizeOutput)
                outputBytes = processed
                runOnUiThread {
                    previewButton.isEnabled = true
                    saveButton.isEnabled = true
                    status.text = "اكتملت المعالجة. استمع للنتيجة أولاً، ثم احفظها إذا أعجبتك."
                }
            } catch (e: Exception) {
                runOnUiThread {
                    status.text = "تعذرت المعالجة: ${e.message ?: "صيغة غير مدعومة"}"
                }
            }
        }.start()
    }

    private fun playSourcePreview() {
        val uri = source ?: return
        if (sourcePlayer?.isPlaying == true) {
            sourcePlayer?.pause()
            sourcePreviewButton.text = "▶ متابعة الصوت الأصلي"
            return
        }
        if (sourcePlayer != null) {
            sourcePlayer?.start()
            sourcePreviewButton.text = "Ⅱ إيقاف مؤقت"
            return
        }
        try {
            stopSourcePreview()
            sourcePlayer = MediaPlayer().apply {
                setOnPreparedListener {
                    timeline.max = it.duration.coerceAtLeast(1)
                    timeline.progress = it.currentPosition
                    positionLabel.text = "00:00 / ${timeLabel(it.duration)}"
                    it.start()
                    sourcePreviewButton.text = "Ⅱ إيقاف مؤقت"
                    status.text = "تشغيل الصوت الأصلي…"
                }
                setOnCompletionListener { stopSourcePreview() }
                setOnErrorListener { _, _, _ ->
                    stopSourcePreview()
                    status.text = "تعذر تشغيل هذا الملف الصوتي"
                    true
                }
                if (uri.scheme == "file") setDataSource(uri.path!!) else setDataSource(this@AudioPitchEditorActivity, uri)
                prepareAsync()
            }
        } catch (e: Exception) {
            stopSourcePreview()
            status.text = "تعذر تشغيل الصوت: " + (e.message ?: "خطأ غير معروف")
        }
    }

    private fun stopSourcePreview() {
        try { sourcePlayer?.stop() } catch (_: Exception) {}
        try { sourcePlayer?.release() } catch (_: Exception) {}
        sourcePlayer = null
        if (::sourcePreviewButton.isInitialized) sourcePreviewButton.text = "▶ الاستماع إلى الصوت الأصلي"
        if (::timeline.isInitialized) { timeline.progress = 0; timeline.isEnabled = source != null }
    }

    private fun playProcessedPreview() {
        if (previewPlayer?.isPlaying == true) { stopProcessedPreview(); return }
        try {
            val bytes = outputBytes ?: throw IllegalStateException("عالج الملف أولاً")
            val file = File(cacheDir, "pitch-preview.wav")
            file.writeBytes(bytes)
            stopProcessedPreview()
            previewPlayer = MediaPlayer().apply {
                setDataSource(file.absolutePath)
                setOnCompletionListener { stopProcessedPreview() }
                prepare()
                start()
            }
            previewButton.text = "■ إيقاف المعاينة"
            status.text = "تتم معاينة الصوت المعدّل…"
        } catch (e: Exception) {
            stopProcessedPreview()
            Toast.makeText(this, e.message ?: "تعذرت معاينة الصوت", Toast.LENGTH_LONG).show()
        }
    }

    private fun stopProcessedPreview() {
        try { previewPlayer?.stop() } catch (_: Exception) {}
        try { previewPlayer?.release() } catch (_: Exception) {}
        previewPlayer = null
        if (::previewButton.isInitialized) previewButton.text = "▶ معاينة الصوت المعدّل"
    }

    private fun saveProcessedFile() {
        if (outputBytes == null) {
            Toast.makeText(this, "عالج الملف أولاً", Toast.LENGTH_SHORT).show()
            return
        }
        stopProcessedPreview()
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "audio/wav"
            putExtra(Intent.EXTRA_TITLE, "MaqamStudio-pitch-edited.wav")
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, 52)
    }

    override fun onDestroy() {
        stopSourcePreview()
        stopProcessedPreview()
        playbackHandler.removeCallbacks(playbackTicker)
        super.onDestroy()
    }

    private fun timeLabel(milliseconds: Int): String {
        val seconds = (milliseconds.coerceAtLeast(0) / 1000)
        return "%02d:%02d".format(seconds / 60, seconds % 60)
    }

    private inner class WaveformView : View(this@AudioPitchEditorActivity) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var levels = FloatArray(0)
        private var playbackProgress = 0f
        fun setLevels(values: FloatArray) { levels = values; invalidate() }
        fun setPlaybackProgress(value: Float) { playbackProgress = value.coerceIn(0f, 1f); invalidate() }
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawColor(Color.rgb(20, 28, 43))
            val center = height / 2f
            paint.color = Color.rgb(65, 82, 108)
            paint.strokeWidth = 1f
            canvas.drawLine(12f, center, width - 12f, center, paint)
            paint.color = Color.rgb(214, 168, 95)
            paint.strokeWidth = 2.2f
            paint.strokeCap = Paint.Cap.ROUND
            if (levels.isEmpty()) {
                paint.textSize = 13f
                paint.textAlign = Paint.Align.CENTER
                canvas.drawText("ستظهر الموجة الصوتية هنا بعد اختيار الملف", width / 2f, center + 5f, paint)
                return
            }
            val step = (width - 24f) / levels.size
            for (i in levels.indices) {
                val amp = levels[i] * (height * 0.43f)
                val x = 12f + i * step
                canvas.drawLine(x, center - amp, x, center + amp, paint)
            }
            paint.color = Color.WHITE
            paint.strokeWidth = 2.5f
            val playheadX = 12f + playbackProgress * (width - 24f)
            canvas.drawLine(playheadX, 8f, playheadX, height - 8f, paint)
        }
    }

    private object WavPitch {
        fun waveform(input: ByteArray, buckets: Int): FloatArray {
            require(input.size >= 44 && String(input, 0, 4) == "RIFF" && String(input, 8, 4) == "WAVE") {
                "الملف ليس WAV صالحاً"
            }
            val b = ByteBuffer.wrap(input).order(ByteOrder.LITTLE_ENDIAN)
            var pos = 12
            var channels = 0
            var bits = 0
            var format = 0
            var dataStart = -1
            var dataSize = 0
            while (pos + 8 <= input.size) {
                val id = String(input, pos, 4)
                val size = b.getInt(pos + 4).coerceAtLeast(0)
                val start = pos + 8
                if (start.toLong() + size > input.size) break
                if (id == "fmt " && size >= 16) {
                    format = b.getShort(start).toInt() and 0xffff
                    channels = b.getShort(start + 2).toInt() and 0xffff
                    bits = b.getShort(start + 14).toInt() and 0xffff
                } else if (id == "data") {
                    dataStart = start
                    dataSize = size
                    break
                }
                pos = start + size + (size and 1)
            }
            require(format == 1 && bits == 16 && channels in 1..2 && dataStart >= 0) {
                "عرض الموجة يدعم WAV PCM ‏16-bit أحادي أو ثنائي القناة"
            }
            val frameBytes = channels * 2
            val frames = dataSize / frameBytes
            require(frames > 0) { "الملف الصوتي فارغ" }
            val src = ByteBuffer.wrap(input).order(ByteOrder.LITTLE_ENDIAN)
            return FloatArray(buckets) { bucket ->
                val from = bucket.toLong() * frames / buckets
                val until = ((bucket + 1L) * frames / buckets).coerceAtLeast(from + 1)
                var peak = 0
                var i = from
                while (i < until && i < frames) {
                    for (ch in 0 until channels) {
                        val sample = src.getShort(dataStart + i.toInt() * frameBytes + ch * 2).toInt()
                        peak = maxOf(peak, kotlin.math.abs(sample))
                    }
                    i++
                }
                peak / 32768f
            }
        }

        fun process(input: ByteArray, shift: Int, gainPercent: Int, compressorPercent: Int, reverbPercent: Int, normalize: Boolean): ByteArray {
            require(input.size >= 44 && String(input, 0, 4) == "RIFF" && String(input, 8, 4) == "WAVE") {
                "الملف ليس WAV صالحاً"
            }
            val b = ByteBuffer.wrap(input).order(ByteOrder.LITTLE_ENDIAN)
            var pos = 12
            var channels = 0; var rate = 0; var bits = 0; var format = 0
            var dataStart = -1; var dataSize = 0
            while (pos + 8 <= input.size) {
                val id = String(input, pos, 4)
                val size = b.getInt(pos + 4).coerceAtLeast(0)
                val start = pos + 8
                if (start + size > input.size) break
                if (id == "fmt " && size >= 16) {
                    format = b.getShort(start).toInt() and 0xffff
                    channels = b.getShort(start + 2).toInt() and 0xffff
                    rate = b.getInt(start + 4)
                    bits = b.getShort(start + 14).toInt() and 0xffff
                } else if (id == "data") {
                    dataStart = start; dataSize = size; break
                }
                pos = start + size + (size and 1)
            }
            require(format == 1 && bits == 16 && channels in 1..2 && dataStart >= 0) {
                "يدعم حالياً WAV PCM ‏16-bit أحادي أو ثنائي القناة فقط"
            }
            val frameBytes = channels * 2
            val frames = dataSize / frameBytes
            require(frames > 1 && rate > 0) { "الملف الصوتي فارغ أو غير صالح" }
            val factor = 2.0.pow(shift / 24.0)
            val outFrames = (frames / factor).roundToInt().coerceAtLeast(1)
            require(outFrames.toLong() * frameBytes + 44 < Int.MAX_VALUE) { "الملف الناتج كبير جداً" }
            val pcm = ByteArray(outFrames * frameBytes)
            val src = ByteBuffer.wrap(input).order(ByteOrder.LITTLE_ENDIAN)
            val dst = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
            val dryGain = gainPercent.coerceIn(0, 200) / 100.0
            val comp = compressorPercent.coerceIn(0, 100) / 100.0
            val room = reverbPercent.coerceIn(0, 50) / 100.0
            val delayFrames = (rate * 0.085).roundToInt().coerceIn(1, rate)
            val delay = Array(channels) { FloatArray(delayFrames) }
            val effected = FloatArray(outFrames * channels)
            var envelope = 0.0
            var delayIndex = 0
            var peak = 0.0
            val threshold = 0.32
            val ratio = 1.0 + comp * 5.0
            for (i in 0 until outFrames) {
                val at = (i * factor).coerceAtMost((frames - 1).toDouble())
                val left = at.toInt()
                val right = (left + 1).coerceAtMost(frames - 1)
                val fraction = at - left
                val dry = DoubleArray(channels)
                var framePeak = 0.0
                for (ch in 0 until channels) {
                    val a = src.getShort(dataStart + left * frameBytes + ch * 2).toInt()
                    val z = src.getShort(dataStart + right * frameBytes + ch * 2).toInt()
                    dry[ch] = ((a + (z - a) * fraction) / 32768.0) * dryGain
                    framePeak = maxOf(framePeak, kotlin.math.abs(dry[ch]))
                }
                envelope = maxOf(framePeak, envelope * 0.992)
                val compressionGain = if (envelope > threshold && comp > 0.0) {
                    (threshold + (envelope - threshold) / ratio) / envelope
                } else 1.0
                for (ch in 0 until channels) {
                    val compressed = dry[ch] * compressionGain
                    val echo = delay[ch][delayIndex].toDouble()
                    delay[ch][delayIndex] = (compressed + echo * 0.28).toFloat().coerceIn(-1.5f, 1.5f)
                    val mixed = compressed * (1.0 - room) + echo * room
                    val limited = kotlin.math.tanh(mixed * 1.12) / kotlin.math.tanh(1.12)
                    val index = i * channels + ch
                    effected[index] = limited.toFloat()
                    peak = maxOf(peak, kotlin.math.abs(limited))
                }
                delayIndex++
                if (delayIndex == delayFrames) delayIndex = 0
            }
            val normalizationGain = if (normalize && peak > 1e-6) minOf(0.98 / peak, 8.0) else 1.0
            for (sample in effected) {
                val value = (sample * normalizationGain * 32767.0).roundToInt().coerceIn(-32768, 32767)
                dst.putShort(value.toShort())
            }
            val out = ByteArrayOutputStream(44 + pcm.size)
            val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            h.put("RIFF".toByteArray()); h.putInt(36 + pcm.size); h.put("WAVE".toByteArray())
            h.put("fmt ".toByteArray()); h.putInt(16); h.putShort(1); h.putShort(channels.toShort())
            h.putInt(rate); h.putInt(rate * frameBytes); h.putShort(frameBytes.toShort()); h.putShort(16)
            h.put("data".toByteArray()); h.putInt(pcm.size)
            out.write(h.array()); out.write(pcm)
            return out.toByteArray()
        }
    }
}
