// 갤럭시에서 외부 앱이 쓸 수 있는 렌즈·줌·해상도·제조사 화질 처리를 화면에 적고, 사진을 찍어 기본 카메라와 비교하게 하는 시험 화면
package com.yeotaeho.cameraprobe

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Size
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import kotlin.math.hypot

@androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
class MainActivity : ComponentActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var liveText: TextView
    private lateinit var reportText: TextView
    private lateinit var reportScroll: ScrollView

    private val report = StringBuilder()
    private val ui = Handler(Looper.getMainLooper())

    private var provider: ProcessCameraProvider? = null
    private var extensions: ExtensionsManager? = null
    private var camera: Camera? = null
    private var capture: ImageCapture? = null
    private var front = false
    private var hiRes = false
    private var mode = ExtensionMode.NONE

    // 미리보기 프레임마다 카메라가 알려 주는 값. 카메라 스레드가 쓰고 화면 스레드가 읽는다.
    @Volatile private var livePhysicalId: String? = null
    @Volatile private var liveFocal: Float? = null
    @Volatile private var liveIso: Int? = null
    @Volatile private var liveExposureNs: Long? = null

    private val liveCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            livePhysicalId = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
            liveFocal = result.get(CaptureResult.LENS_FOCAL_LENGTH)
            liveIso = result.get(CaptureResult.SENSOR_SENSITIVITY)
            liveExposureNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME)
        }
    }

    private val askCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) start() else log("카메라 권한이 없어 시험할 수 없습니다.")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(buildUi())
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) start()
        else askCamera.launch(Manifest.permission.CAMERA)
        tick()
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // ---------- 화면 ----------

    private fun buildUi(): FrameLayout {
        val shade = 0xAA000000.toInt()
        previewView = PreviewView(this)
        liveText = TextView(this).apply {
            setTextColor(Color.YELLOW)
            textSize = 13f
            setBackgroundColor(shade)
            setPadding(24, 12, 24, 12)
        }
        reportText = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 11f
            setTextIsSelectable(true)
            setPadding(24, 12, 24, 12)
        }
        reportScroll = ScrollView(this).apply {
            setBackgroundColor(shade)
            addView(reportText)
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(liveText, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(reportScroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(
                row(
                    button("최소") { zoomTo(0f) },
                    button("1x") { zoomTo(1f) },
                    button("2x") { zoomTo(2f) },
                    button("3x") { zoomTo(3f) },
                    button("5x") { zoomTo(5f) },
                    button("10x") { zoomTo(10f) },
                    button("최대") { zoomTo(Float.MAX_VALUE) },
                ),
            )
            addView(
                row(
                    button("기본") { switchMode(ExtensionMode.NONE) },
                    button("HDR") { switchMode(ExtensionMode.HDR) },
                    button("야간") { switchMode(ExtensionMode.NIGHT) },
                    button("자동") { switchMode(ExtensionMode.AUTO) },
                    button("전면/후면") { front = !front; bind() },
                    button("고해상도") { hiRes = !hiRes; bind() },
                ),
            )
            addView(
                row(
                    button("촬영") { shoot() },
                    button("보고서 숨김/보임") {
                        reportScroll.visibility = if (reportScroll.visibility == View.VISIBLE) View.INVISIBLE else View.VISIBLE
                    },
                    button("보고서 보내기") { share() },
                ),
            )
        }
        return FrameLayout(this).apply {
            addView(previewView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(column, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
    }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 12f
        maxLines = 1
        minWidth = 0
        minimumWidth = 0
        setPadding(0, paddingTop, 0, paddingBottom)
        setOnClickListener { onClick() }
    }

    /** 버튼을 화면 너비에 똑같이 나눠 한 줄에 다 보이게 한다. */
    private fun row(vararg buttons: Button) = LinearLayout(this).apply {
        setBackgroundColor(0xAA000000.toInt())
        buttons.forEach { addView(it, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)) }
    }

    private fun log(text: String) {
        report.append(text)
        if (!text.endsWith("\n")) report.append('\n')
        reportText.text = report.toString()
        reportScroll.post { reportScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun share() {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report.toString())
        startActivity(Intent.createChooser(send, "보고서 보내기"))
    }

    /** 화면 위쪽의 노란 글씨를 1초에 네 번 고친다. */
    private fun tick() {
        val zoom = camera?.cameraInfo?.zoomState?.value
        liveText.text = buildString {
            append(if (front) "전면" else "후면").append(" · ").append(modeName(mode))
            if (hiRes) append(" · 고해상도")
            if (zoom != null) append("\n줌 %.2fx (가능 범위 %.2f ~ %.1f)".format(zoom.zoomRatio, zoom.minZoomRatio, zoom.maxZoomRatio))
            if (mode == ExtensionMode.NONE) {
                append("\n지금 쓰는 렌즈: ").append(livePhysicalId?.let { "물리 카메라 $it" } ?: "알려 주지 않음")
                liveFocal?.let { append(" · 초점거리 %.2fmm".format(it)) }
                liveIso?.let { append("\nISO $it") }
                liveExposureNs?.takeIf { it > 0 }?.let { append(" · 셔터 1/%d초".format((1_000_000_000L / it).coerceAtLeast(1))) }
            } else {
                append("\n이 모드에서는 지금 쓰는 렌즈를 읽지 못합니다.")
            }
        }
        ui.postDelayed({ tick() }, 250)
    }

    // ---------- 카메라 ----------

    private fun start() {
        log("${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        log(runCatching { dumpCamera2() }.getOrElse { "카메라 목록 읽기 실패: $it" })
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            val p = runCatching { providerFuture.get() }.getOrElse {
                log("카메라 연결 준비 실패: $it")
                return@addListener
            }
            provider = p
            val extensionsFuture = ExtensionsManager.getInstanceAsync(this, p)
            extensionsFuture.addListener({
                extensions = runCatching { extensionsFuture.get() }.getOrNull()
                log(describeExtensions())
                bind()
            }, mainExecutor)
        }, mainExecutor)
    }

    private fun switchMode(next: Int) {
        mode = next
        bind()
    }

    private fun bind() {
        val p = provider ?: return
        val base = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        val ext = extensions
        if (mode != ExtensionMode.NONE && (ext == null || !ext.isExtensionAvailable(base, mode))) {
            log("${modeName(mode)} 모드는 이 카메라에서 외부 앱에 열려 있지 않습니다. 기본으로 돌아갑니다.")
            mode = ExtensionMode.NONE
        }
        val selector = if (mode != ExtensionMode.NONE && ext != null) ext.getExtensionEnabledCameraSelector(base, mode) else base

        val previewBuilder = Preview.Builder()
        // 제조사 확장 모드는 자기 세션을 따로 써서 프레임별 값을 받을 수 없다.
        if (mode == ExtensionMode.NONE) Camera2Interop.Extender(previewBuilder).setSessionCaptureCallback(liveCallback)
        val preview = previewBuilder.build().also { it.setSurfaceProvider(previewView.surfaceProvider) }

        val resolution = ResolutionSelector.Builder()
            .setAllowedResolutionMode(
                if (hiRes) ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE
                else ResolutionSelector.PREFER_CAPTURE_RATE_OVER_HIGHER_RESOLUTION,
            )
            .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
            .build()
        val imageCapture = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setResolutionSelector(resolution)
            .build()

        livePhysicalId = null
        liveFocal = null
        liveIso = null
        liveExposureNs = null
        try {
            p.unbindAll()
            val bound = p.bindToLifecycle(this, selector, preview, imageCapture)
            camera = bound
            capture = imageCapture
            val zoom = bound.cameraInfo.zoomState.value
            log(
                "연결됨: ${if (front) "전면" else "후면"} · ${modeName(mode)}${if (hiRes) " · 고해상도" else ""}" +
                    " · 촬영 해상도 ${imageCapture.resolutionInfo?.resolution?.let(::mp) ?: "?"}" +
                    (zoom?.let { " · 줌 %.2f ~ %.1f".format(it.minZoomRatio, it.maxZoomRatio) } ?: ""),
            )
        } catch (e: Exception) {
            camera = null
            capture = null
            log("연결 실패(${modeName(mode)}${if (hiRes) ", 고해상도" else ""}): ${e.javaClass.simpleName} ${e.message}")
            // 확장 모드나 고해상도 때문에 실패했으면 기본 설정으로 한 번만 되돌린다.
            if (mode != ExtensionMode.NONE || hiRes) {
                mode = ExtensionMode.NONE
                hiRes = false
                bind()
            }
        }
    }

    private fun zoomTo(ratio: Float) {
        val bound = camera ?: return
        val zoom = bound.cameraInfo.zoomState.value ?: return
        bound.cameraControl.setZoomRatio(ratio.coerceIn(zoom.minZoomRatio, zoom.maxZoomRatio))
    }

    private fun shoot() {
        val imageCapture = capture ?: return
        val zoom = camera?.cameraInfo?.zoomState?.value?.zoomRatio ?: 1f
        val lens = livePhysicalId
        val label = "${if (front) "front" else "back"}_${modeKey(mode)}${if (hiRes) "_hires" else ""}_${"%.1f".format(zoom)}x"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "probe_${label}_${System.currentTimeMillis()}.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/CameraProbe")
        }
        val options = ImageCapture.OutputFileOptions
            .Builder(contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            .build()
        val startedAt = SystemClock.elapsedRealtime()
        val head = "촬영 %.1fx · %s%s · 렌즈 %s".format(zoom, modeName(mode), if (hiRes) " · 고해상도" else "", lens ?: "?")
        imageCapture.takePicture(options, mainExecutor, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                val took = SystemClock.elapsedRealtime() - startedAt
                log("$head → ${result.savedUri?.let(::describeSaved) ?: "저장 주소를 받지 못함"} · 저장까지 ${took}ms")
            }

            override fun onError(e: ImageCaptureException) {
                log("$head → 실패: ${e.message}")
            }
        })
    }

    /** 저장된 사진의 실제 크기와 촬영 정보를 읽는다. 기본 카메라 사진과 나란히 비교할 값이다. */
    private fun describeSaved(uri: Uri): String = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val bytes = contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: 0L
        val exif = contentResolver.openInputStream(uri)?.use { ExifInterface(it) }
        buildString {
            append(mp(Size(bounds.outWidth, bounds.outHeight))).append(" %.1fMB".format(bytes / 1048576.0))
            if (exif != null) {
                val focal = exif.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0)
                if (focal > 0) append(" · 초점거리 %.2fmm".format(focal))
                // 에뮬레이터처럼 엉뚱한 값을 적어 주는 기기가 있어 말이 되는 범위만 보여 준다.
                exif.getAttribute(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM)?.toIntOrNull()?.takeIf { it in 1..3000 }
                    ?.let { append("(35mm 환산 ${it}mm)") }
                @Suppress("DEPRECATION")
                exif.getAttribute(ExifInterface.TAG_ISO_SPEED_RATINGS)?.let { append(" · ISO $it") }
                val exposure = exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0)
                if (exposure > 0) append(" · 셔터 1/%.0f초".format(1 / exposure))
            }
        }
    }.getOrElse { "저장은 됐지만 파일 정보를 읽지 못함(${it.javaClass.simpleName})" }

    // ---------- 보고서 ----------

    private fun describeExtensions(): String {
        val ext = extensions ?: return "== 제조사 화질 처리(확장 모드) ==\n확장 기능을 불러오지 못했습니다."
        val modes = listOf(
            "HDR" to ExtensionMode.HDR,
            "야간" to ExtensionMode.NIGHT,
            "자동" to ExtensionMode.AUTO,
            "배경 흐림" to ExtensionMode.BOKEH,
            "얼굴 보정" to ExtensionMode.FACE_RETOUCH,
        )
        val sides = listOf("후면" to CameraSelector.DEFAULT_BACK_CAMERA, "전면" to CameraSelector.DEFAULT_FRONT_CAMERA)
        return buildString {
            append("== 제조사 화질 처리 중 외부 앱에 열린 것(확장 모드) ==\n")
            for ((side, selector) in sides) {
                val open = modes.filter { runCatching { ext.isExtensionAvailable(selector, it.second) }.getOrDefault(false) }
                append(side).append(": ").append(if (open.isEmpty()) "없음" else open.joinToString(", ") { it.first }).append('\n')
            }
        }
    }

    private fun dumpCamera2(): String = buildString {
        val manager = getSystemService(CameraManager::class.java)
        val listed = manager.cameraIdList.toList()
        append("== 이 폰이 외부 앱에 보여 주는 카메라 ==\n")
        for (id in listed) {
            val c = manager.getCameraCharacteristics(id)
            append(describe(id, c, null))
            for (physicalId in c.physicalCameraIds.sorted()) {
                if (physicalId in listed) continue
                append(
                    runCatching { describe(physicalId, manager.getCameraCharacteristics(physicalId), id) }
                        .getOrElse { "    [$physicalId] 읽기 실패 ${it.javaClass.simpleName}\n" },
                )
            }
        }
    }

    private fun describe(id: String, c: CameraCharacteristics, parent: String?): String = buildString {
        val facing = when (c.get(CameraCharacteristics.LENS_FACING)) {
            CameraMetadata.LENS_FACING_BACK -> "후면"
            CameraMetadata.LENS_FACING_FRONT -> "전면"
            else -> "외부"
        }
        val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
        val level = when (c.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)) {
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "EXTERNAL"
            else -> "?"
        }
        val indent = if (parent == null) "" else "    "
        append(indent).append('[').append(id).append("] ").append(facing)
        if (parent != null) append(" · ").append(parent).append("번에 묶인 물리 카메라")
        else if (CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA in caps) append(" · 여러 렌즈 묶음")
        append(" · ").append(level).append('\n')

        if (parent == null && c.physicalCameraIds.isNotEmpty()) {
            append("  묶인 물리 카메라: ").append(c.physicalCameraIds.sorted().joinToString(", ")).append('\n')
        }

        val sensor = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        val diagonal = sensor?.let { hypot(it.width, it.height) } ?: 0f
        val focals = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS) ?: FloatArray(0)
        val lens = focals.joinToString(", ") { f ->
            if (diagonal > 0f) "%.2fmm(35mm 환산 %.0fmm)".format(f, f * 43.27f / diagonal) else "%.2fmm".format(f)
        }
        val aperture = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)?.joinToString("/") { "f/%.1f".format(it) }
        val ois = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
            ?.contains(CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON) == true
        append(indent).append("  초점거리 ").append(lens.ifEmpty { "?" })
        if (aperture != null) append(" · ").append(aperture)
        append(" · 손떨림 보정 ").append(if (ois) "있음" else "없음").append('\n')

        if (Build.VERSION.SDK_INT >= 30) {
            c.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.let {
                append(indent).append("  줌 비율 범위 %.2f ~ %.1f\n".format(it.lower, it.upper))
            }
        }

        val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val normal = largest(map?.getOutputSizes(ImageFormat.JPEG))
        val high = largest(map?.getHighResolutionOutputSizes(ImageFormat.JPEG))
        val maxMode = if (Build.VERSION.SDK_INT >= 31) {
            largest(c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)?.getOutputSizes(ImageFormat.JPEG))
        } else {
            null
        }
        append(indent).append("  사진 최대 ").append(normal?.let(::mp) ?: "?")
        if (high != null) append(" · 고해상도 ").append(mp(high))
        if (maxMode != null) append(" · 최대 화소 모드 ").append(mp(maxMode))
        if (CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW in caps) append(" · RAW 가능")
        append('\n')
    }

    private fun largest(sizes: Array<Size>?): Size? = sizes?.maxByOrNull { it.width.toLong() * it.height }

    private fun mp(size: Size): String = "%dx%d (%.1fMP)".format(size.width, size.height, size.width.toLong() * size.height / 1_000_000.0)

    private fun modeName(m: Int) = when (m) {
        ExtensionMode.HDR -> "HDR"
        ExtensionMode.NIGHT -> "야간"
        ExtensionMode.AUTO -> "자동"
        else -> "기본"
    }

    private fun modeKey(m: Int) = when (m) {
        ExtensionMode.HDR -> "hdr"
        ExtensionMode.NIGHT -> "night"
        ExtensionMode.AUTO -> "auto"
        else -> "none"
    }
}
