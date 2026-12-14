package org.mindcraftce.mindcraftUnleashed.core.vision

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

// cpu voxel renderer (amanatides-woo dda) over immutable VisionScene snapshots
// ECO: flat colors and boxes, STANDARD: shaded entity meshes, HEAVY: block and entity textures
class Raycaster(
    private val scene: VisionScene,
    private val width: Int,
    private val height: Int,
    fovDegrees: Double
) {
    val pixels = IntArray(width * height)
    val depth = FloatArray(width * height) { Float.MAX_VALUE }

    // camera basis the mc way (yaw 0 = +Z/south, positive pitch looks down)
    private val fwdX: Double
    private val fwdY: Double
    private val fwdZ: Double
    private val rightX: Double
    private val rightY: Double
    private val rightZ: Double
    private val upX: Double
    private val upY: Double
    private val upZ: Double
    private val tanY = tan(Math.toRadians(fovDegrees) / 2.0)
    private val tanX = tanY * width.toDouble() / height.toDouble()

    private val palColors = scene.palette.colors
    private val palKinds = scene.palette.kinds
    private val palEmissive = scene.palette.emissive
    private val palFaces = if (scene.mode == RenderMode.HEAVY) scene.palette.faces else null
    // past this a 16px texel is under 2/3 of a pixel, use the texture average
    private val texelFadeDistance = 1.5 / 16.0 * height / (2.0 * tanY)

    init {
        val yaw = Math.toRadians(scene.camera.yawDeg.toDouble())
        val pitch = Math.toRadians(scene.camera.pitchDeg.toDouble())
        fwdX = -sin(yaw) * cos(pitch)
        fwdY = -sin(pitch)
        fwdZ = cos(yaw) * cos(pitch)
        var rx = -fwdZ
        var rz = fwdX
        val rl = sqrt(rx * rx + rz * rz)
        if (rl < 1e-9) {
            rx = 1.0
            rz = 0.0
        } else {
            rx /= rl
            rz /= rl
        }
        rightX = rx
        rightY = 0.0
        rightZ = rz
        upX = rightY * fwdZ - rightZ * fwdY
        upY = rightZ * fwdX - rightX * fwdZ
        upZ = rightX * fwdY - rightY * fwdX
    }

    // safe to call in parallel on disjoint row ranges
    fun renderRows(rowStart: Int, rowEnd: Int) {
        val cam = scene.camera
        var lastKey = Long.MIN_VALUE
        var lastSection: VisionSection? = null

        for (py in rowStart until rowEnd) {
            val ndcY = (1.0 - 2.0 * (py + 0.5) / height) * tanY
            val rowBase = py * width
            for (px in 0 until width) {
                val ndcX = (2.0 * (px + 0.5) / width - 1.0) * tanX
                var dx = fwdX + rightX * ndcX + upX * ndcY
                var dy = fwdY + rightY * ndcX + upY * ndcY
                var dz = fwdZ + rightZ * ndcX + upZ * ndcY
                val invLen = 1.0 / sqrt(dx * dx + dy * dy + dz * dz)
                dx *= invLen
                dy *= invLen
                dz *= invLen

                var xi = floor(cam.x).toInt()
                var yi = floor(cam.y).toInt()
                var zi = floor(cam.z).toInt()
                val stepX = if (dx > 0) 1 else -1
                val stepY = if (dy > 0) 1 else -1
                val stepZ = if (dz > 0) 1 else -1
                val tDeltaX = if (abs(dx) < 1e-12) Double.MAX_VALUE else abs(1.0 / dx)
                val tDeltaY = if (abs(dy) < 1e-12) Double.MAX_VALUE else abs(1.0 / dy)
                val tDeltaZ = if (abs(dz) < 1e-12) Double.MAX_VALUE else abs(1.0 / dz)
                var tMaxX = if (tDeltaX == Double.MAX_VALUE) Double.MAX_VALUE
                    else tDeltaX * (if (dx > 0) (xi + 1 - cam.x) else (cam.x - xi))
                var tMaxY = if (tDeltaY == Double.MAX_VALUE) Double.MAX_VALUE
                    else tDeltaY * (if (dy > 0) (yi + 1 - cam.y) else (cam.y - yi))
                var tMaxZ = if (tDeltaZ == Double.MAX_VALUE) Double.MAX_VALUE
                    else tDeltaZ * (if (dz > 0) (zi + 1 - cam.z) else (cam.z - zi))

                var t = 0.0
                var axis = 1
                var tinted = false
                var tintColor = 0
                var tintT = 0.0
                var outColor = -1

                while (t < scene.maxDistance) {
                    if (tMaxX < tMaxY) {
                        if (tMaxX < tMaxZ) {
                            t = tMaxX
                            tMaxX += tDeltaX
                            xi += stepX
                            axis = 0
                        } else {
                            t = tMaxZ
                            tMaxZ += tDeltaZ
                            zi += stepZ
                            axis = 2
                        }
                    } else {
                        if (tMaxY < tMaxZ) {
                            t = tMaxY
                            tMaxY += tDeltaY
                            yi += stepY
                            axis = 1
                        } else {
                            t = tMaxZ
                            tMaxZ += tDeltaZ
                            zi += stepZ
                            axis = 2
                        }
                    }
                    if (t >= scene.maxDistance) break
                    if (yi < scene.bottomY) {
                        if (dy < 0) {
                            outColor = VOID_COLOR
                            break
                        } else {
                            continue
                        }
                    }
                    if (yi > scene.topY) {
                        if (dy > 0) break else continue
                    }

                    val key = packSection(xi shr 4, yi shr 4, zi shr 4)
                    if (key != lastKey) {
                        lastKey = key
                        lastSection = scene.sections[key]
                    }
                    val sec = lastSection
                    if (sec == null || sec.isAllAir) continue
                    // skip palette indices added after this frame's snapshot
                    val pi = sec.blocks[((yi and 15) shl 8) or ((zi and 15) shl 4) or (xi and 15)].toInt() and 0xFFFF
                    if (pi >= palKinds.size) continue
                    when (palKinds[pi]) {
                        BlockKind.PASS -> continue
                        BlockKind.WATER -> {
                            if (!tinted) {
                                tinted = true
                                tintColor = palColors[pi]
                                tintT = t
                            }
                            continue
                        }
                        else -> {
                            outColor = shadeHit(pi, xi, yi, zi, axis, stepX, stepY, stepZ, t, lastKey, sec, dx, dy, dz)
                            break
                        }
                    }
                }

                val i = rowBase + px
                if (outColor >= 0) {
                    depth[i] = t.toFloat()
                    pixels[i] = applyMedia(outColor, tinted, tintColor, t - tintT)
                } else {
                    pixels[i] = applyMedia(skyColor(dx, dy, dz), tinted, tintColor, 8.0)
                }
            }
        }
    }

    private fun shadeHit(
        pi: Int, xi: Int, yi: Int, zi: Int, axis: Int,
        stepX: Int, stepY: Int, stepZ: Int, t: Double,
        hintKey: Long, hintSec: VisionSection?,
        dx: Double, dy: Double, dz: Double
    ): Int {
        val faceShade = when (axis) {
            0 -> 0.62
            2 -> 0.80
            else -> if (stepY < 0) 1.0 else 0.48 // top vs bottom
        }
        // light from the air voxel the ray came from
        val lx = if (axis == 0) xi - stepX else xi
        val ly = if (axis == 1) yi - stepY else yi
        val lz = if (axis == 2) zi - stepZ else zi
        val packed = lightAt(lx, ly, lz, hintKey, hintSec)
        val skyL = (packed shr 4) and 0xF
        val blockL = packed and 0xF
        val emis = palEmissive[pi].toInt()
        var brightness = maxOf(
            blockL / 15.0 * 0.95,
            skyL / 15.0 * scene.env.daylight,
            emis / 15.0
        ).coerceAtLeast(0.04)
        if (brightness > 1.0) brightness = 1.0

        val tc = if (palFaces == null) -1 else texel(palFaces, pi, axis, stepX, stepY, stepZ, t, dx, dy, dz)
        val c = if (tc >= 0) tc else palColors[pi]
        var r = (((c shr 16) and 0xFF) * faceShade * brightness).toInt()
        var g = (((c shr 8) and 0xFF) * faceShade * brightness).toInt()
        var b = ((c and 0xFF) * faceShade * brightness).toInt()

        val fogStart = scene.maxDistance * 0.6
        if (t > fogStart) {
            var f = ((t - fogStart) / (scene.maxDistance - fogStart)).coerceIn(0.0, 1.0)
            f *= f
            val fc = scene.env.fogColor
            r = (r + ((((fc shr 16) and 0xFF) - r) * f)).toInt()
            g = (g + ((((fc shr 8) and 0xFF) - g) * f)).toInt()
            b = (b + (((fc and 0xFF) - b) * f)).toInt()
        }
        return (r shl 16) or (g shl 8) or b
    }

    private fun texel(
        faces: Array<Array<VisionTexture?>?>, pi: Int, axis: Int,
        stepX: Int, stepY: Int, stepZ: Int, t: Double,
        dx: Double, dy: Double, dz: Double
    ): Int {
        if (pi >= faces.size) return -1
        val face = when (axis) {
            0 -> if (stepX > 0) 4 else 5
            1 -> if (stepY < 0) 1 else 0
            else -> if (stepZ > 0) 2 else 3
        }
        val tex = faces[pi]?.get(face) ?: return -1
        if (t > texelFadeDistance * 16.0 / tex.width) return tex.average
        val cam = scene.camera
        val hx = cam.x + dx * t
        val hy = cam.y + dy * t
        val hz = cam.z + dz * t
        val fx = hx - floor(hx)
        val fy = hy - floor(hy)
        val fz = hz - floor(hz)
        val u: Double
        val v: Double
        when (face) {
            0 -> {
                u = fx
                v = 1.0 - fz
            }
            1 -> {
                u = fx
                v = fz
            }
            2 -> {
                u = 1.0 - fx
                v = 1.0 - fy
            }
            3 -> {
                u = fx
                v = 1.0 - fy
            }
            4 -> {
                u = fz
                v = 1.0 - fy
            }
            else -> {
                u = 1.0 - fz
                v = 1.0 - fy
            }
        }
        val tx = (u * tex.width).toInt().coerceIn(0, tex.width - 1)
        val ty = (v * tex.height).toInt().coerceIn(0, tex.height - 1)
        val argb = tex.argb[ty * tex.width + tx]
        // cutout holes (leaves) get a darker average fill, not transparent
        return if ((argb ushr 24) < 128) mulColor(tex.average, 0.6) else argb and 0xFFFFFF
    }

    private fun lightAt(x: Int, y: Int, z: Int, hintKey: Long, hintSec: VisionSection?): Int {
        if (y < scene.bottomY || y > scene.topY) return 0xF0
        val key = packSection(x shr 4, y shr 4, z shr 4)
        val sec = (if (key == hintKey) hintSec else scene.sections[key]) ?: return 0xF0
        val idx = ((y and 15) shl 8) or ((z and 15) shl 4) or (x and 15)
        val sky = sec.skyLight?.let { nibble(it, idx) } ?: 15
        val block = sec.blockLight?.let { nibble(it, idx) } ?: 0
        return (sky shl 4) or block
    }

    private fun applyMedia(color: Int, tinted: Boolean, tintColor: Int, depthInWater: Double): Int {
        var c = color
        if (tinted) {
            val f = (0.35 + depthInWater * 0.03).coerceAtMost(0.8)
            c = lerpColor(c, tintColor, f)
        }
        if (scene.env.underwater) c = lerpColor(c, 0x2A5FB8, 0.4)
        return c
    }

    private fun skyColor(dx: Double, dy: Double, dz: Double): Int {
        val env = scene.env
        var c = if (dy >= 0) {
            lerpColor(env.skyHorizon, env.skyTop, (dy * 1.6).coerceAtMost(1.0))
        } else {
            lerpColor(env.skyHorizon, VOID_COLOR, (-dy * 1.5).coerceAtMost(1.0))
        }
        if (env.hasSky && !env.raining) {
            val sunDot = dx * env.sunX + dy * env.sunY + dz * env.sunZ
            if (sunDot > SUN_DISC_COS) {
                val f = ((sunDot - SUN_DISC_COS) / (1.0 - SUN_DISC_COS)).coerceIn(0.0, 1.0)
                c = lerpColor(c, 0xFFF3C4, f)
            } else if (-sunDot > MOON_DISC_COS) {
                val f = ((-sunDot - MOON_DISC_COS) / (1.0 - MOON_DISC_COS)).coerceIn(0.0, 1.0)
                c = lerpColor(c, 0xD8DCE8, f * 0.8)
            }
        }
        return c
    }

    // call after renderRows so terrain depth is populated
    fun renderEntities(showOccludedLabels: Boolean = true): List<EntityLabel> {
        val labels = ArrayList<EntityLabel>()
        val cam = scene.camera
        for (e in scene.entities) {
            var minSX = Int.MAX_VALUE
            var minSY = Int.MAX_VALUE
            var maxSX = Int.MIN_VALUE
            var maxSY = Int.MIN_VALUE
            var behind = 0
            for (corner in 0 until 8) {
                val wx = (if (corner and 1 == 0) e.minX else e.maxX) - cam.x
                val wy = (if (corner and 2 == 0) e.minY else e.maxY) - cam.y
                val wz = (if (corner and 4 == 0) e.minZ else e.maxZ) - cam.z
                val cx = wx * rightX + wy * rightY + wz * rightZ
                val cy = wx * upX + wy * upY + wz * upZ
                var cz = wx * fwdX + wy * fwdY + wz * fwdZ
                if (cz < 0.05) {
                    behind++
                    cz = 0.05
                }
                val sx = (width / 2.0 * (1.0 + cx / (cz * tanX))).toInt()
                val sy = (height / 2.0 * (1.0 - cy / (cz * tanY))).toInt()
                if (sx < minSX) minSX = sx
                if (sx > maxSX) maxSX = sx
                if (sy < minSY) minSY = sy
                if (sy > maxSY) maxSY = sy
            }
            if (behind == 8) continue
            val x0 = minSX.coerceIn(0, width - 1)
            val x1 = maxSX.coerceIn(0, width - 1)
            val y0 = minSY.coerceIn(0, height - 1)
            val y1 = maxSY.coerceIn(0, height - 1)
            if (minSX > width - 1 || maxSX < 0 || minSY > height - 1 || maxSY < 0) continue

            val color = EntityCategory.COLORS[e.category.coerceIn(0, EntityCategory.COLORS.size - 1)]
            if (e.mesh != null && scene.mode != RenderMode.ECO) {
                val visible = rasterizeMesh(e.mesh, color)
                if ((visible || showOccludedLabels) && e.name.isNotBlank() && e.distance < 40.0 && y0 > 8) {
                    labels.add(EntityLabel(e.name, (x0 + x1) / 2, y0 - 2, color))
                }
                continue
            }
            // bias depth to the nearest box corner so entities on the ground aren't hidden by the floor
            val halfDiag = sqrt(
                (e.maxX - e.minX) * (e.maxX - e.minX) +
                    (e.maxY - e.minY) * (e.maxY - e.minY) +
                    (e.maxZ - e.minZ) * (e.maxZ - e.minZ)
            ) / 2.0
            val testDepth = (e.distance - halfDiag - 0.5).toFloat()

            var visible = false
            for (py in y0..y1) {
                val rowBase = py * width
                for (px in x0..x1) {
                    val i = rowBase + px
                    if (depth[i] < testDepth) continue
                    visible = true
                    val edge = px == x0 || px == x1 || py == y0 || py == y1
                    pixels[i] = if (edge) color else lerpColor(pixels[i], color, 0.45)
                }
            }
            if ((visible || showOccludedLabels) && e.name.isNotBlank() && e.distance < 40.0 && y0 > 8) {
                labels.add(EntityLabel(e.name, (x0 + x1) / 2, y0 - 2, color))
            }
        }
        return labels
    }

    private fun rasterizeMesh(m: EntityMesh, color: Int): Boolean {
        val env = scene.env
        val textured = scene.mode == RenderMode.HEAVY
        var brightness = maxOf(m.blockLight / 15.0 * 0.95, m.skyLight / 15.0 * env.daylight).coerceAtLeast(0.04)
        if (brightness > 1.0) brightness = 1.0
        val fogStart = scene.maxDistance * 0.6
        val sx = DoubleArray(4)
        val sy = DoubleArray(4)
        val iz = DoubleArray(4)
        val uz = DoubleArray(4)
        val vz = DoubleArray(4)
        val halfW = width / 2.0
        val halfH = height / 2.0

        var visible = false
        for (q in 0 until m.quadCount) {
            var behind = false
            for (k in 0 until 4) {
                val o = (q * 4 + k) * 3
                val wx = m.pos[o].toDouble()
                val wy = m.pos[o + 1].toDouble()
                val wz = m.pos[o + 2].toDouble()
                val cz = wx * fwdX + wy * fwdY + wz * fwdZ
                if (cz < 0.05) {
                    behind = true
                    break
                }
                val cx = wx * rightX + wy * rightY + wz * rightZ
                val cy = wx * upX + wy * upY + wz * upZ
                sx[k] = halfW * (1.0 + cx / (cz * tanX))
                sy[k] = halfH * (1.0 - cy / (cz * tanY))
                iz[k] = 1.0 / cz
                uz[k] = m.uv[(q * 4 + k) * 2] * iz[k]
                vz[k] = m.uv[(q * 4 + k) * 2 + 1] * iz[k]
            }
            if (behind) continue

            val mat = m.materials[m.material[q].toInt() and 0xFF]
            val tex = if (textured) mat.texture else null
            val base = if (tex == null) color else 0
            val nx = m.normal[q * 3]
            val ny = m.normal[q * 3 + 1]
            val nz = m.normal[q * 3 + 2]
            val faceShade = nx * nx * 0.62 + nz * nz * 0.80 + ny * ny * (if (ny > 0) 1.0 else 0.48)
            val light = faceShade * brightness
            if (rasterizeTriangle(0, 1, 2, sx, sy, iz, uz, vz, tex, mat.tint, base, light, fogStart)) visible = true
            if (rasterizeTriangle(0, 2, 3, sx, sy, iz, uz, vz, tex, mat.tint, base, light, fogStart)) visible = true
        }
        return visible
    }

    private fun rasterizeTriangle(
        a: Int, b: Int, c: Int,
        sx: DoubleArray, sy: DoubleArray, iz: DoubleArray, uz: DoubleArray, vz: DoubleArray,
        tex: VisionTexture?, tint: Int, flat: Int, light: Double, fogStart: Double
    ): Boolean {
        val area = (sx[b] - sx[a]) * (sy[c] - sy[a]) - (sy[b] - sy[a]) * (sx[c] - sx[a])
        if (abs(area) < 1e-9) return false
        val invArea = 1.0 / area
        val minX = maxOf(0, floor(minOf(sx[a], sx[b], sx[c])).toInt())
        val maxX = minOf(width - 1, floor(maxOf(sx[a], sx[b], sx[c])).toInt())
        val minY = maxOf(0, floor(minOf(sy[a], sy[b], sy[c])).toInt())
        val maxY = minOf(height - 1, floor(maxOf(sy[a], sy[b], sy[c])).toInt())
        if (minX > maxX || minY > maxY) return false
        val fc = scene.env.fogColor
        var visible = false

        for (py in minY..maxY) {
            val cy = py + 0.5
            val ndcY = (1.0 - 2.0 * cy / height) * tanY
            val rowBase = py * width
            for (px in minX..maxX) {
                val cx = px + 0.5
                // consistent sign test accepts either winding
                val w0 = ((sx[b] - cx) * (sy[c] - cy) - (sy[b] - cy) * (sx[c] - cx)) * invArea
                val w1 = ((sx[c] - cx) * (sy[a] - cy) - (sy[c] - cy) * (sx[a] - cx)) * invArea
                val w2 = 1.0 - w0 - w1
                if (w0 < 0 || w1 < 0 || w2 < 0) continue
                val izp = w0 * iz[a] + w1 * iz[b] + w2 * iz[c]
                val ndcX = (2.0 * cx / width - 1.0) * tanX
                val dist = (1.0 / izp) * sqrt(1.0 + ndcX * ndcX + ndcY * ndcY)
                val i = rowBase + px
                if (dist >= depth[i]) continue

                var col: Int
                if (tex != null) {
                    val u = (w0 * uz[a] + w1 * uz[b] + w2 * uz[c]) / izp
                    val v = (w0 * vz[a] + w1 * vz[b] + w2 * vz[c]) / izp
                    val tx = (u * tex.width).toInt().coerceIn(0, tex.width - 1)
                    val ty = (v * tex.height).toInt().coerceIn(0, tex.height - 1)
                    val argb = tex.argb[ty * tex.width + tx]
                    if ((argb ushr 24) < 128) continue
                    col = if (tint == 0xFFFFFF) argb and 0xFFFFFF else multiplyColor(argb, tint)
                } else {
                    col = flat
                }
                var r = (((col shr 16) and 0xFF) * light).toInt()
                var g = (((col shr 8) and 0xFF) * light).toInt()
                var bl = ((col and 0xFF) * light).toInt()
                if (dist > fogStart) {
                    var f = ((dist - fogStart) / (scene.maxDistance - fogStart)).coerceIn(0.0, 1.0)
                    f *= f
                    r = (r + ((((fc shr 16) and 0xFF) - r) * f)).toInt()
                    g = (g + ((((fc shr 8) and 0xFF) - g) * f)).toInt()
                    bl = (bl + (((fc and 0xFF) - bl) * f)).toInt()
                }
                col = (r shl 16) or (g shl 8) or bl
                pixels[i] = if (scene.env.underwater) lerpColor(col, 0x2A5FB8, 0.4) else col
                depth[i] = dist.toFloat()
                visible = true
            }
        }
        return visible
    }

    companion object {
        const val VOID_COLOR = 0x14141C
        private val SUN_DISC_COS = cos(Math.toRadians(3.0))
        private val MOON_DISC_COS = cos(Math.toRadians(1.8))
    }
}

fun lerpColor(a: Int, b: Int, t: Double): Int {
    val f = t.coerceIn(0.0, 1.0)
    val r = (((a shr 16) and 0xFF) + ((((b shr 16) and 0xFF) - ((a shr 16) and 0xFF)) * f)).toInt()
    val g = (((a shr 8) and 0xFF) + ((((b shr 8) and 0xFF) - ((a shr 8) and 0xFF)) * f)).toInt()
    val bl = ((a and 0xFF) + (((b and 0xFF) - (a and 0xFF)) * f)).toInt()
    return (r shl 16) or (g shl 8) or bl
}

fun multiplyColor(a: Int, b: Int): Int {
    val r = ((a shr 16) and 0xFF) * ((b shr 16) and 0xFF) / 255
    val g = ((a shr 8) and 0xFF) * ((b shr 8) and 0xFF) / 255
    val bl = (a and 0xFF) * (b and 0xFF) / 255
    return (r shl 16) or (g shl 8) or bl
}

private fun mulColor(c: Int, f: Double): Int {
    val r = (((c shr 16) and 0xFF) * f).toInt().coerceIn(0, 255)
    val g = (((c shr 8) and 0xFF) * f).toInt().coerceIn(0, 255)
    val b = ((c and 0xFF) * f).toInt().coerceIn(0, 255)
    return (r shl 16) or (g shl 8) or b
}

fun computeSceneEnv(
    timeOfDay: Long,
    dimension: String,
    raining: Boolean,
    underwater: Boolean,
    cameraSkyLight: Int = 15
): SceneEnv {
    val env = when (dimension) {
        "the_nether" -> SceneEnv(
            daylight = 0.28, skyTop = 0x1A0606, skyHorizon = 0x330D0A, fogColor = 0x330D0A,
            sunX = 0.0, sunY = 0.0, sunZ = 0.0, hasSky = false,
            underwater = underwater, raining = false
        )
        "the_end" -> SceneEnv(
            daylight = 0.32, skyTop = 0x0A0A14, skyHorizon = 0x16162A, fogColor = 0x16162A,
            sunX = 0.0, sunY = 0.0, sunZ = 0.0, hasSky = false,
            underwater = underwater, raining = false
        )
        else -> {
            val t = ((timeOfDay % 24000) + 24000) % 24000
            val a = 2.0 * PI * (t - 6000.0) / 24000.0
            val sunX = -sin(a)
            val sunY = cos(a)
            var daylight = (0.5 + sunY * 2.5).coerceIn(0.07, 1.0)
            if (raining) daylight *= 0.7
            var top = mulColor(0x78A7FF, 0.25 + daylight * 0.75)
            var horizon = mulColor(0xC2D8F5, 0.2 + daylight * 0.8)
            if (raining) {
                top = lerpColor(top, 0x5A6472, 0.65)
                horizon = lerpColor(horizon, 0x707880, 0.65)
            }
            SceneEnv(
                daylight = daylight, skyTop = top, skyHorizon = horizon, fogColor = horizon,
                sunX = sunX, sunY = sunY, sunZ = 0.0, hasSky = true,
                underwater = underwater, raining = raining
            )
        }
    }
    if (cameraSkyLight > 0) return env
    // skyLight 0 uses dark cave fog so maxed-out rays don't look like open sky
    return SceneEnv(
        daylight = env.daylight, skyTop = 0x07070A, skyHorizon = 0x0B0B10, fogColor = 0x0B0B10,
        sunX = 0.0, sunY = 0.0, sunZ = 0.0, hasSky = false,
        underwater = env.underwater, raining = env.raining
    )
}
