package org.mindcraftce.mindcraftUnleashed.client.agent

import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.util.Mth
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.Vec3
import org.mindcraftce.mindcraftUnleashed.client.compat.currentScreen
import org.mindcraftce.mindcraftUnleashed.client.skills.yawToward
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.sqrt
import kotlin.random.Random

private const val CLOSE_RANGE = 4.5
private const val NOTICE_RANGE = 16.0
private const val KEEP_RANGE = 8.0
private const val FOV_HALF_DEG = 70.0
private const val FOCUS_LINGER_MS = 3_000L
private const val EXTERNAL_PAUSE_MS = 5_000L

class IdleLook(private val agent: Agent) {
    private val random = Random.Default
    private var lastYaw: Float? = null
    private var lastPitch = 0f
    private var pausedUntil = 0L
    private var focus: Player? = null
    private var focusUntil = 0L
    private var glanceYaw = 0f
    private var glancePitch = 0f
    private var glanceEntity: LivingEntity? = null
    private var nextGlanceAt = 0L

    fun tick(client: Minecraft) {
        val player = client.player
        val now = System.currentTimeMillis()
        if (player == null || !player.isAlive || client.level == null || client.currentScreen() != null ||
            !agent.config.behavior.idleLook || agent.actionManager.isBusy || agent.modeRunner.isRunning ||
            agent.navigation.isPathing) {
            idle(now)
            return
        }
        lastYaw?.let { yaw ->
            if (abs(Mth.wrapDegrees(player.yRot - yaw)) > 0.5f || abs(player.xRot - lastPitch) > 0.5f) pausedUntil = now + EXTERNAL_PAUSE_MS
        }
        if (now < pausedUntil) {
            lastYaw = null
            return
        }

        val watched = pickFocus(player, now)
        if (watched != null) {
            turnToward(player, watched.eyePosition, maxStep = 18f, ease = 0.35f)
        } else {
            if (now >= nextGlanceAt) newGlance(player, now)
            val entity = glanceEntity?.takeIf { it.isAlive && it.distanceTo(player) < 12f }
            if (entity != null) turnToward(player, entity.eyePosition, maxStep = 10f, ease = 0.2f)
            else turn(player, glanceYaw, glancePitch, maxStep = 6f, ease = 0.15f)
        }
        lastYaw = player.yRot
        lastPitch = player.xRot
    }

    private fun idle(now: Long) {
        lastYaw = null
        focus = null
        nextGlanceAt = now + 800
    }

    private fun pickFocus(self: LocalPlayer, now: Long): Player? {
        val others = self.level().players().filter { it !== self && it.isAlive && !it.isSpectator }
        val wanted = others.filter { p ->
            val d = p.distanceTo(self).toDouble()
            d <= CLOSE_RANGE || (d <= NOTICE_RANGE && self.hasLineOfSight(p) &&
                angleDeg(self.getViewVector(1f), p.eyePosition.subtract(self.eyePosition)) <= FOV_HALF_DEG &&
                isStaringAt(p.getViewVector(1f), p.eyePosition, self.eyePosition, d))
        }.minByOrNull { it.distanceToSqr(self) }
        if (wanted != null) {
            focus = wanted
            focusUntil = now + FOCUS_LINGER_MS
            return wanted
        }
        val kept = focus?.takeIf { it.isAlive && it in others && it.distanceTo(self) <= KEEP_RANGE && now < focusUntil }
        if (kept == null && focus != null) {
            focus = null
            nextGlanceAt = now + 1_500
        }
        return kept
    }

    private fun newGlance(self: LocalPlayer, now: Long) {
        nextGlanceAt = now + 2_500 + random.nextLong(4_500)
        glanceEntity = if (random.nextFloat() < 0.3f) {
            self.level().getEntitiesOfClass(LivingEntity::class.java, self.boundingBox.inflate(10.0)) {
                it !== self && it.isAlive && self.hasLineOfSight(it)
            }.randomOrNull(random)
        } else null
        val swing = if (random.nextFloat() < 0.2f) 140f else 70f
        glanceYaw = self.yRot + (random.nextFloat() * 2 - 1) * swing
        glancePitch = -20f + random.nextFloat() * 35f
    }

    private fun turnToward(self: LocalPlayer, target: Vec3, maxStep: Float, ease: Float) {
        val d = target.subtract(self.eyePosition)
        val pitch = Math.toDegrees(-atan2(d.y, sqrt(d.x * d.x + d.z * d.z))).toFloat()
        turn(self, yawToward(d.x, d.z), pitch, maxStep, ease)
    }

    private fun turn(self: LocalPlayer, yaw: Float, pitch: Float, maxStep: Float, ease: Float) {
        self.yRot += easedStep(Mth.wrapDegrees(yaw - self.yRot), maxStep, ease)
        self.xRot = (self.xRot + easedStep(pitch - self.xRot, maxStep, ease)).coerceIn(-90f, 90f)
    }

    fun reset() {
        lastYaw = null
        pausedUntil = 0L
        focus = null
        glanceEntity = null
    }
}

// keeps a min step so eased turns actually reach the target
internal fun easedStep(delta: Float, maxStep: Float, ease: Float): Float {
    if (abs(delta) < 0.3f) return delta
    val step = (delta * ease).coerceIn(-maxStep, maxStep)
    return if (abs(step) < 0.3f) 0.3f * Math.signum(delta) else step
}

internal fun angleDeg(a: Vec3, b: Vec3): Double {
    val len = a.length() * b.length()
    if (len < 1e-9) return 180.0
    return Math.toDegrees(acos((a.dot(b) / len).coerceIn(-1.0, 1.0)))
}

internal fun isStaringAt(view: Vec3, eye: Vec3, target: Vec3, distance: Double): Boolean {
    val tolerance = maxOf(6.0, Math.toDegrees(atan(0.9 / distance.coerceAtLeast(0.1))))
    return angleDeg(view, target.subtract(eye)) <= tolerance
}
