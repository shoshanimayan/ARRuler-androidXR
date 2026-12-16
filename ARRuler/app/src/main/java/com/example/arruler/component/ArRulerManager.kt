package com.example.arruler.component

import android.content.Context
import android.os.SystemClock
import android.util.Log
import android.widget.TextView
import androidx.core.graphics.toColorInt
import androidx.xr.arcore.ArDevice
import androidx.xr.arcore.Hand
import androidx.xr.arcore.HandJointType
import androidx.xr.arcore.TrackingState
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.IntSize2d
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.GltfModelEntity
import androidx.xr.scenecore.PanelEntity
import androidx.xr.scenecore.scene
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.sqrt

enum class HandSide { LEFT, RIGHT }

class ArRulerManager(
    private val context: Context,
    private val session: Session,
    private val scope: CoroutineScope,
    private val onStatusUpdate: ((String) -> Unit)? = null
) {
    companion object {
        private const val TAG = "ArRulerManager"
        private const val CUBE_HALF_SCALE = 0.5f

        private const val PINCH_START_DISTANCE_M = 0.020f
        private const val PINCH_END_DISTANCE_M = 0.035f
        private const val MIN_VALID_MEASUREMENT_M = 0.025f
        private const val POST_RELEASE_COOLDOWN_MS = 500L
    }

    private val gltfLoader = RulerGltfLoader(session)

    private var leftHandJob: Job? = null
    private var rightHandJob: Job? = null
    private var headTrackingJob: Job? = null

    private var activeHand: HandSide? = null
    private var lastPinchEndTimeMs: Long = 0L
    private var latestHeadPosition: Vector3? = null

    private var activeStartPoint: Vector3? = null
    private var committedStartPoint: Vector3? = null
    private var committedEndPoint: Vector3? = null

    private var startMarker: GltfModelEntity? = null
    private var endMarker: GltfModelEntity? = null
    private var liveLine: GltfModelEntity? = null
    private var finalLine: GltfModelEntity? = null

    private var labelPanel: PanelEntity? = null
    private var labelTextView: TextView? = null

    private val markerSize = 0.04f
    private val lineThickness = 0.01f
    private val panelLocalOffset = Vector3(0f, 0.07f, 0f)
    private val flipPanelFrontFace = true

    suspend fun initialize() {
        val entities = gltfLoader.createEntities(parent = session.scene.activitySpace)
        startMarker = entities.startMarker
        endMarker = entities.endMarker
        liveLine = entities.liveLine
        finalLine = entities.finalLine

        createMeasurementLabelPanel()
        Log.d(TAG, "initialize() complete: glTF entities and measurement panel created")
    }

    private fun createMeasurementLabelPanel() {
        val textView = TextView(context).apply {
            text = "0.00 in"
            textSize = 24f
            setTextColor("#FFFFFF".toColorInt())
            setBackgroundColor("#DD1A1A1A".toColorInt())
            setPadding(32, 16, 32, 16)
        }
        labelTextView = textView

        labelPanel = PanelEntity.create(
            session = session,
            view = textView,
            pixelDimensions = IntSize2d(320, 128),
            name = "RulerMeasurementPanel",
            pose = Pose.Identity
        ).apply {
            parent = session.scene.activitySpace
            setEnabled(false)
        }
    }

    fun startTracking() {
        val leftHand = Hand.left(session)
        val rightHand = Hand.right(session)
        val arDevice = ArDevice.getInstance(session)

        Log.d(TAG, "startTracking: leftHand=$leftHand, rightHand=$rightHand")

        headTrackingJob = scope.launch {
            arDevice.state.collect { deviceState ->
                val headInActivitySpace = session.scene.perceptionSpace.transformPoseTo(
                    deviceState.devicePose,
                    session.scene.activitySpace
                )
                latestHeadPosition = headInActivitySpace.translation
                updateBillboardPose()
            }
        }

        if (leftHand != null) {
            leftHandJob = scope.launch {
                leftHand.state.collect { handState ->
                    processHandState(HandSide.LEFT, handState)
                }
            }
        }

        if (rightHand != null) {
            rightHandJob = scope.launch {
                rightHand.state.collect { handState ->
                    processHandState(HandSide.RIGHT, handState)
                }
            }
        }
    }

    private fun processHandState(side: HandSide, handState: Hand.State) {
        if (handState.trackingState != TrackingState.TRACKING) {
            if (activeHand == side) {
                Log.d(TAG, "$side hand lost tracking, restoring last committed measurement")
                cancelActiveMeasurement()
            }
            return
        }

        val thumbPerceptionPose = handState.handJoints[HandJointType.THUMB_TIP] ?: return
        val indexPerceptionPose = handState.handJoints[HandJointType.INDEX_TIP] ?: return

        val perceptionSpace = session.scene.perceptionSpace
        val activitySpace = session.scene.activitySpace

        val thumbPose = perceptionSpace.transformPoseTo(thumbPerceptionPose, activitySpace)
        val indexPose = perceptionSpace.transformPoseTo(indexPerceptionPose, activitySpace)

        val pinchDistance = distance(thumbPose.translation, indexPose.translation)
        val pinchMidpoint = Vector3.lerp(thumbPose.translation, indexPose.translation, 0.5f)
        val nowMs = SystemClock.elapsedRealtime()

        when (activeHand) {
            null -> {
                if (nowMs - lastPinchEndTimeMs < POST_RELEASE_COOLDOWN_MS) return

                if (pinchDistance < PINCH_START_DISTANCE_M) {
                    activeHand = side
                    Log.d(TAG, "Pinch START on $side at $pinchMidpoint (dist=$pinchDistance)")
                    onPinchStart(pinchMidpoint)
                }
            }

            side -> {
                if (pinchDistance > PINCH_END_DISTANCE_M) {
                    activeHand = null
                    lastPinchEndTimeMs = nowMs
                    Log.d(TAG, "Pinch END on $side at $pinchMidpoint (dist=$pinchDistance)")
                    onPinchEnd(pinchMidpoint)
                } else {
                    onPinchMove(pinchMidpoint)
                }
            }

            HandSide.LEFT, HandSide.RIGHT -> {
                // Ignore the non-active hand while another hand holds the pinch lock
            }
        }
    }

    private fun onPinchStart(point: Vector3) {
        activeStartPoint = point

        endMarker?.setEnabled(false)
        finalLine?.setEnabled(false)
        labelPanel?.setEnabled(false)

        val scaledMarker = markerSize * CUBE_HALF_SCALE
        startMarker?.let { marker ->
            marker.setEnabled(true)
            marker.setPose(Pose(point, Quaternion.Identity))
            marker.setScale(Vector3(scaledMarker, scaledMarker, scaledMarker))
        }

        liveLine?.let { line ->
            line.setEnabled(true)
            updateBeamTransform(line, point, point, lineThickness)
        }

        onStatusUpdate?.invoke("Measuring... Move pinched hand and release.")
    }

    private fun onPinchMove(currentPoint: Vector3) {
        val start = activeStartPoint ?: return
        liveLine?.let { line ->
            updateBeamTransform(line, start, currentPoint, lineThickness)
        }

        val inches = distance(start, currentPoint) * 39.3701f
        onStatusUpdate?.invoke(String.format(Locale.US, "Measuring: %.2f in", inches))
    }

    private fun onPinchEnd(releasePoint: Vector3) {
        val start = activeStartPoint ?: return
        activeStartPoint = null
        liveLine?.setEnabled(false)

        val meters = distance(start, releasePoint)
        if (meters < MIN_VALID_MEASUREMENT_M) {
            Log.d(TAG, "Ignoring accidental micro-pinch (dist=${meters}m < ${MIN_VALID_MEASUREMENT_M}m)")
            restoreCommittedMeasurement()
            return
        }

        committedStartPoint = start
        committedEndPoint = releasePoint
        renderCommittedMeasurement(start, releasePoint)
    }

    private fun renderCommittedMeasurement(start: Vector3, end: Vector3) {
        val scaledMarker = markerSize * CUBE_HALF_SCALE

        startMarker?.let { marker ->
            marker.setEnabled(true)
            marker.setPose(Pose(start, Quaternion.Identity))
            marker.setScale(Vector3(scaledMarker, scaledMarker, scaledMarker))
        }

        endMarker?.let { marker ->
            marker.setEnabled(true)
            marker.setPose(Pose(end, Quaternion.Identity))
            marker.setScale(Vector3(scaledMarker, scaledMarker, scaledMarker))
        }

        finalLine?.let { line ->
            line.setEnabled(true)
            updateBeamTransform(line, start, end, lineThickness)
        }

        val meters = distance(start, end)
        val inches = meters * 39.3701f
        val formatted = String.format(Locale.US, "%.2f in", inches)

        labelTextView?.text = formatted
        labelPanel?.setEnabled(true)
        updateBillboardPose()

        Log.d(TAG, "Committed measurement: $formatted at end=$end")
        onStatusUpdate?.invoke("Measured: $formatted (Pinch again to measure new)")
    }

    private fun restoreCommittedMeasurement() {
        val prevStart = committedStartPoint
        val prevEnd = committedEndPoint
        if (prevStart != null && prevEnd != null) {
            renderCommittedMeasurement(prevStart, prevEnd)
        } else {
            startMarker?.setEnabled(false)
            endMarker?.setEnabled(false)
            finalLine?.setEnabled(false)
            labelPanel?.setEnabled(false)
            onStatusUpdate?.invoke("Pinch (left or right hand) to start measuring.")
        }
    }

    private fun cancelActiveMeasurement() {
        activeHand = null
        activeStartPoint = null
        liveLine?.setEnabled(false)
        restoreCommittedMeasurement()
    }

    private fun updateBeamTransform(
        beamEntity: GltfModelEntity,
        start: Vector3,
        end: Vector3,
        thickness: Float
    ) {
        val delta = end - start
        val length = delta.length
        val halfThickness = thickness * CUBE_HALF_SCALE

        if (length < 0.001f) {
            beamEntity.setPose(Pose(start, Quaternion.Identity))
            beamEntity.setScale(Vector3(halfThickness, halfThickness, halfThickness))
            return
        }

        val midpoint = (start + end) * 0.5f
        val forward = normalize(delta)
        val rotation = directionToQuaternion(forward)

        beamEntity.setPose(Pose(midpoint, rotation))
        beamEntity.setScale(Vector3(halfThickness, halfThickness, length * CUBE_HALF_SCALE))
    }

    private fun updateBillboardPose() {
        val panel = labelPanel ?: return
        if (!panel.isEnabled()) return

        val end = committedEndPoint ?: return
        val panelPos = end + panelLocalOffset
        val headPos = latestHeadPosition

        if (headPos == null) {
            panel.setPose(Pose(panelPos, Quaternion.Identity))
            return
        }

        val yawRotation = horizontalLookAtQuaternion(from = panelPos, to = headPos)
        val finalRotation = if (flipPanelFrontFace) {
            yawRotation * Quaternion.fromAxisAngle(Vector3.Up, 180f)
        } else {
            yawRotation
        }

        panel.setPose(Pose(panelPos, finalRotation))
    }

    private fun horizontalLookAtQuaternion(from: Vector3, to: Vector3): Quaternion {
        val dx = to.x - from.x
        val dz = to.z - from.z
        val horizLen = sqrt(dx * dx + dz * dz)
        if (horizLen < 1e-5f) return Quaternion.Identity

        val dir = Vector3(dx / horizLen, 0f, dz / horizLen)
        return directionToQuaternion(dir)
    }

    private fun directionToQuaternion(targetDir: Vector3): Quaternion {
        val forward = Vector3.Forward
        val dot = (forward.x * targetDir.x + forward.y * targetDir.y + forward.z * targetDir.z)
            .coerceIn(-1f, 1f)
        if (dot > 0.9999f) return Quaternion.Identity
        if (dot < -0.9999f) {
            val fallbackUp = if (abs(targetDir.y) < 0.99f) Vector3.Up else Vector3.Right
            return Quaternion.fromAxisAngle(fallbackUp, 180f)
        }

        val cx = forward.y * targetDir.z - forward.z * targetDir.y
        val cy = forward.z * targetDir.x - forward.x * targetDir.z
        val cz = forward.x * targetDir.y - forward.y * targetDir.x
        val axis = normalize(Vector3(cx, cy, cz))
        val angleDeg = Math.toDegrees(acos(dot).toDouble()).toFloat()
        return Quaternion.fromAxisAngle(axis, angleDeg)
    }

    private fun normalize(v: Vector3): Vector3 {
        val len = v.length
        if (len < 1e-6f) return Vector3.Forward
        return Vector3(v.x / len, v.y / len, v.z / len)
    }

    private fun resetAllState() {
        activeStartPoint = null
        committedStartPoint = null
        committedEndPoint = null
        startMarker?.setEnabled(false)
        endMarker?.setEnabled(false)
        liveLine?.setEnabled(false)
        finalLine?.setEnabled(false)
        labelPanel?.setEnabled(false)
    }

    private fun distance(a: Vector3, b: Vector3): Float {
        val dx = a.x - b.x
        val dy = a.y - b.y
        val dz = a.z - b.z
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    fun stopTracking() {
        leftHandJob?.cancel()
        rightHandJob?.cancel()
        headTrackingJob?.cancel()
        activeHand = null
        resetAllState()
    }
}