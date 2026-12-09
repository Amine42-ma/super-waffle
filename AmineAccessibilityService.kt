package com.amine.app.assistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * خدمة إمكانية الوصول: تسمح للمساعد بتنفيذ أوامر النظام (رجوع، الرئيسية…)
 * والضغط على عناصر الشاشة والكتابة، وبقراءة النصوص الظاهرة عندما تحتاج مهمة
 * من عدة خطوات أن ترى نتيجة الخطوة السابقة.
 *
 * حدود ثابتة في الكود: لا تُقرأ حقول كلمات المرور، ولا يُضغط (عبر clickText) على أزرار
 * الدفع أو الشراء أو الحذف أو الإرسال أو التحويل، ولا يُكتب في حقل كلمة مرور.
 * الاستثناءان الوحيدان لزر الإرسال، وكلاهما بطلب المستخدم الصريح:
 * sendWhatsApp داخل واتساب، وsendInAiApp داخل تطبيقات الذكاء الاصطناعي المسموحة وفقط أثناء مهمة «ابدأ».
 */
class AmineAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        // بعد إعادة تشغيل الهاتف يتصل النظام بهذه الخدمة تلقائياً، فنحاول إيقاظ المساعد
        // من هنا. إن منع النظام ذلك يظهر إشعار «اضغط ليعود أمين» بدلاً منه.
        if (AssistantPrefs.isEnabled(this)) AssistantService.startIfAllowed(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun global(name: String): Boolean = when (name) {
        "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
        "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
        "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
        "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
        "quick_settings" -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
        "lock" -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
        "screenshot" -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
        else -> false
    }

    /** يضغط على أول عنصر ظاهر يحتوي النص. يرفض الأزرار الحساسة (دفع، حذف، إرسال…). */
    fun clickText(text: String): Boolean {
        if (text.isBlank() || isSensitive(text) || onProtectedScreen()) return false
        val root = rootInActiveWindow ?: return false
        var matches = root.findAccessibilityNodeInfosByText(text)
        // إن لم تجد مطابقة أندرويد المباشرة شيئاً (يحدث مع التشكيل/الهمزات أو حين يكون
        // النص في hintText فقط)، نعيد المحاولة بمطابقة نص مُطبَّعة على كامل الشجرة.
        if (matches.isNullOrEmpty()) {
            val found = ArrayList<AccessibilityNodeInfo>()
            findByNormalizedText(root, ArabicText.normalize(text), found)
            matches = found
        }
        // الأولوية للضغط المباشر على عنصر (أو أب له) قابل للضغط.
        for (node in matches) {
            if (isSensitive(node.text) || isSensitive(node.contentDescription)) continue
            var current: AccessibilityNodeInfo? = node
            while (current != null) {
                if (isSensitive(current.text) || isSensitive(current.contentDescription)) break
                if (current.isClickable && current.isEnabled) {
                    return current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                }
                current = current.parent
            }
        }
        // احتياطاً: لمسة على مركز العنصر إن لم يوجد أب قابل للضغط (واجهات مخصصة).
        for (node in matches) {
            if (isSensitive(node.text) || isSensitive(node.contentDescription)) continue
            if (node.isVisibleToUser && tapCenter(node)) return true
        }
        return false
    }

    /**
     * يضغط زر «إرسال» في محادثة واتساب المفتوحة، وفي واتساب فقط (لا في أي تطبيق آخر).
     * لا يوجد الزر إلا إذا كانت خانة الرسالة غير فارغة، فلا يُرسل شيء فارغ.
     * يُستدعى فقط من whatsapp_send المقفل بنية المستخدم الصريحة (SendIntent).
     */
    fun sendWhatsApp(): Boolean {
        val root = rootInActiveWindow ?: return false
        val pkg = root.packageName?.toString().orEmpty()
        if (pkg != "com.whatsapp" && pkg != "com.whatsapp.w4b") return false
        val byId = root.findAccessibilityNodeInfosByViewId("$pkg:id/send")
        val target = byId?.firstOrNull { it.isVisibleToUser } ?: findSendButton(root) ?: return false
        var current: AccessibilityNodeInfo? = target
        while (current != null) {
            if (current.isClickable && current.isEnabled) {
                return current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            current = current.parent
        }
        return tapCenter(target)
    }

    /** احتياطاً إن تغيّر معرّف الزر: عنصر ظاهر وصفه بالضبط «إرسال» أو Send. */
    private fun findSendButton(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isVisibleToUser) {
            val label = node.contentDescription?.toString()?.let { ArabicText.normalize(it) }
            if (label == "ارسال" || label == "send") return node
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            findSendButton(child)?.let { return it }
        }
        return null
    }

    fun typeText(text: String): Boolean {
        if (onProtectedScreen()) return false
        val root = rootInActiveWindow ?: return false
        // أغلب شاشات الدردشة لا تضع التركيز في حقل الكتابة تلقائياً بعد فتح المحادثة،
        // فإن لم يوجد حقل مركَّز عليه الآن نبحث عن أول حقل كتابة ظاهر وغير حقل كلمة مرور.
        val target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: findEditable(root)
            ?: return false
        if (target.isPassword) return false
        if (!target.isFocused) {
            target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        }
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    /** أول حقل كتابة ظاهر وغير حقل كلمة مرور في الشجرة، يُستعمل حين لا يوجد تركيز مسبق. */
    private fun findEditable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isVisibleToUser && node.isEditable && !node.isPassword) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            findEditable(child)?.let { return it }
        }
        return null
    }

    /** مطابقة احتياطية بنص مُطبَّع (تشكيل/همزات موحدة) على النص أو الوصف أو hintText. */
    private fun findByNormalizedText(
        node: AccessibilityNodeInfo,
        needle: String,
        out: MutableList<AccessibilityNodeInfo>
    ) {
        if (needle.isBlank() || out.size >= 20) return
        val label = listOf(node.text, node.contentDescription, node.hintText)
            .firstOrNull { !it.isNullOrBlank() }
            ?.toString()
        if (label != null && ArabicText.normalize(label).contains(needle)) out += node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            findByNormalizedText(child, needle, out)
        }
    }

    fun scroll(down: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val node = findScrollable(root) ?: return false
        return node.performAction(
            if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        )
    }

    /**
     * ملخص نصي لما يظهر الآن على الشاشة، يُرسل إلى الـ API فقط عندما تحتاج مهمة
     * من عدة خطوات أن ترى النتيجة. لا يتضمن حقول كلمات المرور.
     */
    fun snapshot(): String {
        val root = rootInActiveWindow ?: return "تعذر قراءة الشاشة الآن."
        val lines = ArrayList<String>()
        collect(root, lines, 0)
        return buildString {
            append("التطبيق الظاهر: ").append(root.packageName?.toString().orEmpty()).append('\n')
            if (lines.isEmpty()) {
                append("(لا توجد نصوص أو أزرار ظاهرة)")
            } else {
                lines.forEach { appendLine(it) }
            }
        }
    }

    private fun collect(node: AccessibilityNodeInfo, out: MutableList<String>, depth: Int) {
        if (out.size >= MAX_NODES || depth > MAX_DEPTH) return
        if (!node.isVisibleToUser) return
        if (node.isPassword) return

        val label = listOf(node.text, node.contentDescription, node.hintText)
            .firstOrNull { !it.isNullOrBlank() }
            ?.toString()
            ?.replace('\n', ' ')
            ?.trim()
            ?.take(MAX_LABEL)
        val kinds = ArrayList<String>(3)
        if (node.isClickable) kinds += "ضغط"
        if (node.isEditable) kinds += "حقل كتابة"
        if (node.isScrollable) kinds += "تمرير"

        if (label != null || node.isEditable) {
            val line = StringBuilder("- ")
            if (label != null) line.append('"').append(label).append('"')
            if (kinds.isNotEmpty()) line.append(" [").append(kinds.joinToString("، ")).append(']')
            out += line.toString()
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collect(child, out, depth + 1)
        }
    }

    // ───────────────────────── مهمة «ابدأ» مع تطبيق ذكاء اصطناعي آخر ─────────────────────────

    /** يُفعَّل من الخدمة فقط أثناء مهمة بدأها المستخدم بقوله «ابدأ»، ويُطفأ عند انتهائها أو إيقافها. */
    @Volatile
    var relayArmed: Boolean = false

    fun foregroundPackage(): String? = rootInActiveWindow?.packageName?.toString()

    /**
     * نص الشاشة الظاهر بترتيبه من الأعلى إلى الأسفل (آخر [maxChars] حرفاً)، بلا حقول الكتابة ولا الأزرار القصيرة،
     * لقراءة رد الذكاء الآخر. لا يتضمن حقول كلمات المرور.
     */
    fun readScreenText(maxChars: Int): String {
        val root = rootInActiveWindow ?: return ""
        val out = StringBuilder()
        collectText(root, out, 0, arrayOf(""))
        return if (out.length > maxChars) out.substring(out.length - maxChars) else out.toString()
    }

    private fun collectText(node: AccessibilityNodeInfo, out: StringBuilder, depth: Int, last: Array<String>) {
        if (depth > MAX_TEXT_DEPTH || out.length > TEXT_CAP) return
        if (!node.isVisibleToUser || node.isPassword) return
        if (!node.isEditable) {
            val label = labelOf(node)?.trim()
            if (!label.isNullOrEmpty() && label != last[0] && (!node.isClickable || label.length > 60)) {
                out.append(label).append('\n')
                last[0] = label
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectText(child, out, depth + 1, last)
        }
    }

    /** هل يظهر زر «إيقاف» التوليد؟ أي أن الذكاء الآخر ما زال يكتب رده. */
    fun isGenerating(): Boolean {
        val root = rootInActiveWindow ?: return false
        val found = ArrayList<AccessibilityNodeInfo>()
        collectMatching(root, 0, found) { node ->
            labelOf(node)?.let { ArabicText.normalize(it) in STOP_LABELS } == true
        }
        return found.isNotEmpty()
    }

    /**
     * يضغط زر «إرسال» في تطبيق ذكاء اصطناعي من القائمة المسموحة فقط، وفقط إن كانت مهمة «ابدأ» مفعّلة
     * ([relayArmed]). لا يضغط إلا عنصراً اسمه بالضبط «إرسال/Send»، فلا يضغط «إيقاف» ولا غيره.
     */
    fun sendInAiApp(): Boolean {
        if (!relayArmed) return false
        val root = rootInActiveWindow ?: return false
        if (root.packageName?.toString().orEmpty() !in AI_APP_PACKAGES) return false
        val found = ArrayList<AccessibilityNodeInfo>()
        collectMatching(root, 0, found) { node ->
            labelOf(node)?.let { ArabicText.normalize(it) in SEND_LABELS } == true
        }
        // الأقرب إلى أسفل الشاشة (بجانب خانة الكتابة).
        val target = found.maxByOrNull { node ->
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            bounds.bottom
        } ?: return false
        var current: AccessibilityNodeInfo? = target
        while (current != null) {
            if (current.isClickable && current.isEnabled) {
                return current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            current = current.parent
        }
        return tapCenter(target)
    }

    private fun labelOf(node: AccessibilityNodeInfo): String? =
        listOf(node.contentDescription, node.text).firstOrNull { !it.isNullOrBlank() }?.toString()

    private fun collectMatching(
        node: AccessibilityNodeInfo,
        depth: Int,
        out: MutableList<AccessibilityNodeInfo>,
        matches: (AccessibilityNodeInfo) -> Boolean
    ) {
        if (depth > MAX_TEXT_DEPTH || out.size >= 30) return
        if (node.isVisibleToUser && !node.isPassword && matches(node)) out += node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectMatching(child, depth + 1, out, matches)
        }
    }

    private fun tapCenter(node: AccessibilityNodeInfo): Boolean {
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        if (bounds.isEmpty) return false
        val path = Path().apply { moveTo(bounds.exactCenterX(), bounds.exactCenterY()) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 60L))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    private fun findScrollable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isScrollable) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            findScrollable(child)?.let { return it }
        }
        return null
    }

    // ───────────────────────── v9.1: رؤية مفهرسة وإيماءات ─────────────────────────

    /** عنصر ظاهر برقمه كما رآه النموذج في آخر لقطة. */
    private class Seen(val node: AccessibilityNodeInfo, val label: String, val bounds: Rect)

    @Volatile
    private var seen: List<Seen> = emptyList()

    /** true منذ آخر لقطة حتى أول أمر يغيّر الشاشة؛ بعدها تصبح الأرقام قديمة ولا تُقبل. */
    @Volatile
    private var seenFresh = false

    fun invalidateSeen() {
        seenFresh = false
    }

    /**
     * لقطة للشاشة بعناصر مرقّمة (الاسم، الصفات، إحداثيات المركز) ليضغط النموذج بالرقم أو بالإحداثيات،
     * بما في ذلك الأيقونات التي بلا اسم. لا تتضمن حقول كلمات المرور.
     */
    fun snapshotIndexed(): String {
        val root = rootInActiveWindow
        if (root == null) {
            seen = emptyList()
            seenFresh = false
            return "تعذر قراءة الشاشة الآن."
        }
        val found = ArrayList<Seen>()
        collectSeen(root, found, 0)
        seen = found
        seenFresh = true
        val metrics = resources.displayMetrics
        return buildString {
            append("التطبيق الظاهر: ").append(root.packageName?.toString().orEmpty()).append('\n')
            append("حجم الشاشة: ").append(metrics.widthPixels).append('x').append(metrics.heightPixels)
            append(if (findScrollable(root) != null) " | يوجد محتوى قابل للتمرير\n" else "\n")
            if (found.isEmpty()) {
                append("(لا عناصر مقروءة هنا؛ قد تكون واجهة مخصصة أو لعبة. جرّب swipe أو tap بإحداثيات.)")
            } else {
                found.forEachIndexed { i, s -> appendLine(describe(i + 1, s)) }
            }
        }
    }

    private fun collectSeen(node: AccessibilityNodeInfo, out: MutableList<Seen>, depth: Int) {
        if (out.size >= MAX_SEEN || depth > MAX_DEPTH) return
        if (!node.isVisibleToUser || node.isPassword) return
        val label = labelFor(node)
        if (label != null || node.isClickable || node.isEditable) {
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            if (!bounds.isEmpty) out += Seen(node, label.orEmpty(), bounds)
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectSeen(child, out, depth + 1)
        }
    }

    /** اسم العنصر: نصه أو وصفه أو تلميحه، وإلا اسم معرّفه البرمجي للأزرار بلا اسم (مثل id:like_button). */
    private fun labelFor(node: AccessibilityNodeInfo): String? {
        val raw = listOf(node.text, node.contentDescription, node.hintText)
            .firstOrNull { !it.isNullOrBlank() }
            ?.toString()?.replace('\n', ' ')?.trim()?.take(MAX_LABEL)
        if (!raw.isNullOrEmpty()) return raw
        if (node.isClickable || node.isEditable) {
            val id = node.viewIdResourceName?.substringAfter(":id/", "").orEmpty()
            if (id.isNotBlank()) return "id:" + id.take(40)
        }
        return null
    }

    private fun describe(index: Int, s: Seen): String {
        val n = s.node
        val flags = ArrayList<String>(5)
        if (n.isClickable) flags += "ضغط"
        if (n.isEditable) flags += "حقل كتابة"
        if (n.isScrollable) flags += "تمرير"
        if (n.isCheckable) flags += if (n.isChecked) "مفعّل" else "غير مفعّل"
        if (!n.isEnabled) flags += "معطّل"
        if ((n.isClickable || n.isCheckable) && isSensitiveTarget(n)) flags += "محظور"
        return buildString {
            append(index).append(". ")
            if (s.label.isNotEmpty()) append('"').append(s.label).append('"') else append("(بلا اسم)")
            if (flags.isNotEmpty()) append(" [").append(flags.joinToString("، ")).append(']')
            append(" @").append(s.bounds.centerX()).append(',').append(s.bounds.centerY())
        }
    }

    /** يضغط (أو يضغط مطولاً أو مرتين) العنصر ذا الرقم من آخر لقطة. يرفض الأزرار الحساسة. */
    suspend fun tapIndex(index: Int, mode: TapMode): ActResult {
        if (!seenFresh) return ActResult(false, STALE)
        val entry = seen.getOrNull(index - 1) ?: return ActResult(false, "الرقم $index غير موجود في آخر لقطة للشاشة.")
        if (onProtectedScreen()) return ActResult(false, PROTECTED)
        val node = entry.node
        if (!node.refresh() || !node.isVisibleToUser) return ActResult(false, STALE)
        if (isSensitiveTarget(node)) return ActResult(false, SENSITIVE_REFUSAL)
        if (mode == TapMode.TAP) {
            clickableAncestor(node)?.let { if (it.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return ActResult(true) }
        }
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        if (bounds.isEmpty) return ActResult(false, STALE)
        return touch(bounds.exactCenterX(), bounds.exactCenterY(), mode)
    }

    /** يضغط إحداثيات محددة. إن كان تحتها زر حساس (دفع، حذف، إرسال…) يرفض. */
    suspend fun tapXY(x: Int, y: Int, mode: TapMode): ActResult {
        val m = resources.displayMetrics
        if (x < 0 || y < 0 || x >= m.widthPixels || y >= m.heightPixels) {
            return ActResult(false, "الإحداثيات خارج الشاشة (${m.widthPixels}x${m.heightPixels}).")
        }
        if (onProtectedScreen()) return ActResult(false, PROTECTED)
        val hit = rootInActiveWindow?.let { hitTest(it, x, y, 0) }
        if (hit != null && isSensitiveTarget(hit)) return ActResult(false, SENSITIVE_REFUSAL)
        return touch(x.toFloat(), y.toFloat(), mode)
    }

    /** سحب بالإصبع على الشاشة كلها: up = نحو الأعلى (الفيديو التالي في تيك توك)، down، left، right. */
    suspend fun swipe(direction: String): ActResult {
        if (onProtectedScreen()) return ActResult(false, PROTECTED)
        val m = resources.displayMetrics
        val w = m.widthPixels.toFloat()
        val h = m.heightPixels.toFloat()
        val p = when (direction) {
            "up" -> floatArrayOf(w * 0.5f, h * 0.72f, w * 0.5f, h * 0.28f)
            "down" -> floatArrayOf(w * 0.5f, h * 0.28f, w * 0.5f, h * 0.72f)
            "left" -> floatArrayOf(w * 0.8f, h * 0.5f, w * 0.2f, h * 0.5f)
            "right" -> floatArrayOf(w * 0.2f, h * 0.5f, w * 0.8f, h * 0.5f)
            else -> return ActResult(false, "اتجاه السحب غير معروف. استعمل up أو down أو left أو right.")
        }
        val path = Path().apply {
            moveTo(p[0], p[1])
            lineTo(p[2], p[3])
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 350L))
            .build()
        return if (dispatch(gesture)) ActResult(true) else ActResult(false, GESTURE_FAILED)
    }

    /** يكتب في حقل محدد برقمه (وليس بالضرورة المركَّز عليه). لا يكتب في حقل كلمة مرور. */
    fun typeAt(index: Int, text: String): ActResult {
        if (!seenFresh) return ActResult(false, STALE)
        val entry = seen.getOrNull(index - 1) ?: return ActResult(false, "الرقم $index غير موجود في آخر لقطة للشاشة.")
        if (onProtectedScreen()) return ActResult(false, PROTECTED)
        val node = entry.node
        if (!node.refresh()) return ActResult(false, STALE)
        if (!node.isEditable || node.isPassword) return ActResult(false, "العنصر $index ليس حقل كتابة.")
        node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) ActResult(true)
        else ActResult(false, "تعذرت الكتابة في الحقل $index.")
    }

    /**
     * يضغط Enter في حقل البحث المركَّز عليه. مقفل في الكود على حقول البحث وشريط العنوان فقط،
     * حتى لا يتحول إلى إرسال رسالة في تطبيقات المحادثة (التي لها قفلها الخاص).
     */
    fun submitSearch(): ActResult {
        if (onProtectedScreen()) return ActResult(false, PROTECTED)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return ActResult(false, "ضغط Enter يحتاج أندرويد 11 أو أحدث. اضغط زر البحث أو أول اقتراح بدلاً منه.")
        }
        val field = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: return ActResult(false, "لا يوجد حقل كتابة مركَّز عليه الآن.")
        if (field.isPassword || !looksLikeSearchField(field)) {
            return ActResult(false, "لن أضغط Enter إلا في حقل بحث. اضغط زر البحث أو أول اقتراح بدلاً منه.")
        }
        val ok = field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        if (ok) invalidateSeen()
        return if (ok) ActResult(true) else ActResult(false, "تعذر تنفيذ البحث.")
    }

    private fun looksLikeSearchField(field: AccessibilityNodeInfo): Boolean {
        val joined = listOf(field.hintText, field.contentDescription, field.viewIdResourceName, field.className)
            .joinToString(" ") { it?.toString().orEmpty() }
        val text = ArabicText.normalize(joined)
        return SEARCH_HINTS.any { text.contains(it) }
    }

    /** ينتظر حتى تستقر الشاشة (لا تتغير عناصرها) أو تنتهي المهلة، بدل انتظار ثابت. */
    suspend fun awaitSettled(minMs: Long = 450L, maxMs: Long = 3000L) {
        delay(minMs)
        var waited = minMs
        var last = screenSignature()
        var stable = 0
        while (waited < maxMs && stable < 2) {
            delay(250L)
            waited += 250L
            val now = screenSignature()
            if (now == last) stable++ else {
                stable = 0
                last = now
            }
        }
    }

    /** بصمة بسيطة لما يظهر الآن (التطبيق وأسماء العناصر)، لنعرف إن تغيّرت الشاشة. */
    fun screenSignature(): Int {
        val root = rootInActiveWindow ?: return 0
        val lines = ArrayList<String>()
        collect(root, lines, 0)
        return (root.packageName?.toString().orEmpty().hashCode() * 31) + lines.hashCode()
    }

    // ── إيماءات ──

    private suspend fun touch(x: Float, y: Float, mode: TapMode): ActResult {
        fun stroke(start: Long, duration: Long) =
            GestureDescription.StrokeDescription(Path().apply { moveTo(x, y) }, start, duration)
        val builder = GestureDescription.Builder()
        when (mode) {
            TapMode.TAP -> builder.addStroke(stroke(0L, 60L))
            TapMode.LONG -> builder.addStroke(stroke(0L, 800L))
            TapMode.DOUBLE -> {
                builder.addStroke(stroke(0L, 50L))
                builder.addStroke(stroke(160L, 50L))
            }
        }
        return if (dispatch(builder.build())) ActResult(true) else ActResult(false, GESTURE_FAILED)
    }

    private suspend fun dispatch(gesture: GestureDescription): Boolean =
        suspendCancellableCoroutine { cont ->
            val accepted = dispatchGesture(
                gesture,
                object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                },
                null
            )
            if (!accepted && cont.isActive) cont.resume(false)
        }

    private fun clickableAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = node
        var hops = 0
        while (current != null && hops < 8) {
            if (current.isClickable && current.isEnabled) return current
            current = current.parent
            hops++
        }
        return null
    }

    /** أعمق عنصر ظاهر يحتوي النقطة (الأخير في الترتيب هو الأعلى رسماً). */
    private fun hitTest(node: AccessibilityNodeInfo, x: Int, y: Int, depth: Int): AccessibilityNodeInfo? {
        if (depth > MAX_DEPTH || !node.isVisibleToUser) return null
        val b = Rect()
        node.getBoundsInScreen(b)
        if (!b.contains(x, y)) return null
        for (i in node.childCount - 1 downTo 0) {
            val child = node.getChild(i) ?: continue
            hitTest(child, x, y, depth + 1)?.let { return it }
        }
        return node
    }

    // ── الحدود الثابتة في الكود (لا في البرومبت) ──

    /** شاشات تثبيت التطبيقات ومنح الصلاحيات: لا يلمسها المساعد أبداً. */
    private fun onProtectedScreen(): Boolean =
        rootInActiveWindow?.packageName?.toString().orEmpty() in PROTECTED_PACKAGES

    /**
     * هل الضغط على هذا العنصر دفع أو شراء أو حذف أو إرسال أو تحويل؟ نفحص العنصر وآباءه حتى أقرب
     * عنصر قابل للضغط (نصاً ووصفاً ومعرّفاً)، ثم أبناءه القريبين (زر قد يكون اسمه في ابنه).
     */
    private fun isSensitiveTarget(start: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = start
        var hops = 0
        while (current != null && hops < 8) {
            if (isSensitiveNode(current)) return true
            if (current.isClickable) return descendantsSensitive(current, 0, intArrayOf(40))
            current = current.parent
            hops++
        }
        return descendantsSensitive(start, 0, intArrayOf(40))
    }

    private fun isSensitiveNode(node: AccessibilityNodeInfo): Boolean {
        if (isSensitive(node.text) || isSensitive(node.contentDescription)) return true
        val id = node.viewIdResourceName?.substringAfter(":id/", "").orEmpty()
        return id.isNotBlank() && isSensitive(id)
    }

    private fun descendantsSensitive(node: AccessibilityNodeInfo, depth: Int, budget: IntArray): Boolean {
        if (depth > 3 || budget[0] <= 0) return false
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            budget[0]--
            if (isSensitiveNode(child)) return true
            if (descendantsSensitive(child, depth + 1, budget)) return true
        }
        return false
    }

    /** هل يحتوي النص كلمة دفع أو شراء أو حذف أو إرسال أو تحويل؟ */
    private fun isSensitive(text: CharSequence?): Boolean {
        if (text.isNullOrBlank()) return false
        val words = ArabicText.normalize(text.toString()).split(' ')
        return words.any { it in SENSITIVE }
    }

    companion object {
        private const val MAX_NODES = 60
        private const val MAX_SEEN = 80
        private const val MAX_DEPTH = 40
        private const val MAX_LABEL = 80

        private val SENSITIVE: Set<String> = setOf(
            "دفع", "ادفع", "الدفع", "شراء", "اشتر", "اشتري", "الشراء",
            "حذف", "احذف", "الحذف",
            "ارسال", "ارسل", "الارسال",
            "تاكيد", "اكد", "تحويل", "اشتراك", "اشترك",
            "pay", "buy", "purchase", "checkout", "order", "subscribe",
            "delete", "remove", "erase", "send", "submit", "confirm", "transfer",
            "uninstall", "wipe", "factory"
        ).map { ArabicText.normalize(it) }.toSet()

        private const val MAX_TEXT_DEPTH = 80

        private const val STALE =
            "تغيّرت الشاشة منذ لقطتك فأرقامها قديمة. اطلب الشاشة من جديد (actions فارغة مع more=true) ثم استعمل الأرقام الجديدة."
        private const val SENSITIVE_REFUSAL =
            "هذا الزر يبدو دفعاً أو شراءً أو حذفاً أو إرسالاً أو تحويلاً، ولن أضغطه. على المستخدم أن يفعل ذلك بنفسه."
        private const val PROTECTED =
            "هذه شاشة تثبيت تطبيق أو منح صلاحيات، ولا ألمسها. على المستخدم أن يتولاها بنفسه."
        private const val GESTURE_FAILED = "رفض النظام تنفيذ اللمسة."

        /** كلمات تدل على حقل بحث أو شريط عنوان (يُسمح فيها بـ Enter). */
        private val SEARCH_HINTS = listOf("search", "بحث", "query", "url", "omnibox", "address", "find")

        /** شاشات لا يلمسها المساعد: مثبّت التطبيقات وشاشات منح الصلاحيات. */
        private val PROTECTED_PACKAGES: Set<String> = setOf(
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.samsung.android.packageinstaller",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller"
        )
        private const val TEXT_CAP = 60_000

        /** تطبيقات الذكاء الاصطناعي المسموح بالإرسال فيها أثناء مهمة «ابدأ». */
        val AI_APP_PACKAGES: Set<String> = setOf(
            "com.anthropic.claude",
            "com.openai.chatgpt",
            "com.google.android.apps.bard",
            "com.deepseek.chat"
        )

        private val SEND_LABELS: Set<String> = setOf(
            "send", "send message", "ارسال", "ارسال الرساله"
        ).map { ArabicText.normalize(it) }.toSet()

        private val STOP_LABELS: Set<String> = setOf(
            "stop", "stop response", "stop generating", "stop streaming", "stop answering",
            "ايقاف", "ايقاف الرد", "ايقاف التوليد"
        ).map { ArabicText.normalize(it) }.toSet()

        @Volatile
        var instance: AmineAccessibilityService? = null
            private set
    }
}

/** نتيجة أمر على الشاشة: نجح، أو سبب الرفض/الفشل بجملة قصيرة تُعاد للنموذج. */
data class ActResult(val ok: Boolean, val note: String? = null)

/** نوع اللمسة: ضغطة، ضغط مطوّل، أو ضغطتان متتاليتان (مثل الإعجاب بفيديو). */
enum class TapMode { TAP, LONG, DOUBLE }
