package org.mindcraftce.mindcraftUnleashed.client.vision

import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.Minecraft
import net.minecraft.client.model.Model
import net.minecraft.client.model.geom.ModelPart
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.entity.EntityRenderer
import net.minecraft.client.renderer.entity.state.EntityRenderState
import net.minecraft.client.renderer.entity.state.HumanoidRenderState
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState
import net.minecraft.client.renderer.rendertype.RenderType
import net.minecraft.client.renderer.state.level.CameraRenderState
import net.minecraft.client.renderer.texture.TextureAtlasSprite
import net.minecraft.resources.Identifier
import net.minecraft.world.entity.Entity
import org.joml.Vector3f
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.IdentityHashMap
import java.util.Optional
import org.mindcraftce.mindcraftUnleashed.core.vision.EntityMaterial
import org.mindcraftce.mindcraftUnleashed.core.vision.EntityMesh
import org.mindcraftce.mindcraftUnleashed.core.vision.RenderMode
import org.mindcraftce.mindcraftUnleashed.core.vision.VisionTexture

// captures posed entity meshes on main thread via a Proxy SubmitNodeCollector (handles 26.x interface changes)
class EntityMeshes(private val client: Minecraft, private val textures: VisionTextures) {

    private val camera = CameraRenderState()
    private var builder: MeshBuilder? = null
    private var textured = false

    private val chains = IdentityHashMap<ModelPart, HashMap<String, Array<ModelPart>>>()
    private val renderTypeTextures = IdentityHashMap<RenderType, Optional<Identifier>>()

    private val collector = Proxy.newProxyInstance(
        SubmitNodeCollector::class.java.classLoader, arrayOf(SubmitNodeCollector::class.java)
    ) { proxy, method, args -> handle(proxy, method, args) } as SubmitNodeCollector

    fun capture(entity: Entity, camX: Double, camY: Double, camZ: Double, mode: RenderMode): EntityMesh? {
        val b = MeshBuilder()
        builder = b
        textured = mode == RenderMode.HEAVY
        try {
            @Suppress("UNCHECKED_CAST")
            val renderer = client.entityRenderDispatcher.getRenderer(entity) as EntityRenderer<Entity, EntityRenderState>
            val state = renderer.createRenderState(entity, 1f)
            if (mode == RenderMode.STANDARD) stillPose(state)
            val offset = renderer.getRenderOffset(state)
            val poseStack = PoseStack()
            poseStack.translate(state.x - camX + offset.x, state.y - camY + offset.y, state.z - camZ + offset.z)
            renderer.submit(state, poseStack, collector, camera)
            if (b.quads == 0) return null
            val lc = state.lightCoords
            return b.build(skyLight = (lc shr 20) and 0xF, blockLight = (lc shr 4) and 0xF)
        } catch (_: Exception) {
            return null
        } catch (_: LinkageError) {
            return null
        } finally {
            builder = null
        }
    }

    // neutral rest pose, keeps sneaking
    private fun stillPose(state: EntityRenderState) {
        state.ageInTicks = 0f
        if (state is LivingEntityRenderState) {
            state.walkAnimationPos = 0f
            state.walkAnimationSpeed = 0f
            state.wornHeadAnimationPos = 0f
            state.yRot = 0f
            state.xRot = 0f
            state.deathTime = 0f
        }
        if (state is HumanoidRenderState) {
            state.swimAmount = 0f
            state.isFallFlying = false
            state.isVisuallySwimming = false
            state.isUsingItem = false
            state.ticksUsingItem = 0f
        }
    }

    private fun handle(proxy: Any, method: Method, args: Array<Any?>?): Any? {
        when (method.name) {
            "order" -> return proxy
            "hashCode" -> return System.identityHashCode(proxy)
            "equals" -> return proxy === args?.getOrNull(0)
            "toString" -> return "VisionSubmitCapture"
        }
        if (method.isDefault) return InvocationHandler.invokeDefault(proxy, method, *(args ?: emptyArray()))
        if (args == null) return null
        when (method.name) {
            // (model, state, poseStack, renderType, light, overlay, tint, sprite/uvMapping, ...)
            "submitModel" -> {
                val model = args[0] as? Model<*> ?: return null
                val state = args[1] ?: return null
                val poseStack = args[2] as? PoseStack ?: return null
                val renderType = args[3] as? RenderType ?: return null
                val tint = args[6] as? Int ?: -1
                if (renderType.isOutline || (tint ushr 24) < 0x80) return null
                @Suppress("UNCHECKED_CAST")
                (model as Model<Any>).setupAnim(state)
                addPart(model.root(), poseStack, material(renderType, args[7], tint))
            }
            // 26.1: (part, poseStack, renderType, light, overlay, sprite, sheeted, foil, tint, ...)
            "submitModelPart" -> {
                val part = args[0] as? ModelPart ?: return null
                val poseStack = args[1] as? PoseStack ?: return null
                val renderType = args[2] as? RenderType ?: return null
                val tint = args.getOrNull(8) as? Int ?: -1
                if (renderType.isOutline || (tint ushr 24) < 0x80) return null
                addPart(part, poseStack, material(renderType, args[5], tint))
            }
        }
        return null
    }

    private fun material(renderType: RenderType, uvMapping: Any?, tint: Int): Int {
        val b = builder ?: return 0
        val texId = if (!textured) null else when (uvMapping) {
            // sprite-mapped models (armor trims etc) use sprite-local uvs
            is TextureAtlasSprite -> VisionTextures.spriteResource(uvMapping.contents().name())
            null -> textureOf(renderType)
            else -> null
        }
        return b.material(texId?.let { textures.get(it) }, tint and 0xFFFFFF)
    }

    private fun textureOf(renderType: RenderType): Identifier? = renderTypeTextures.getOrPut(renderType) {
        Optional.ofNullable(runCatching {
            val setup = RenderType::class.java.getDeclaredField("state").apply { isAccessible = true }.get(renderType)
            val bindings = setup.javaClass.getDeclaredField("textures").apply { isAccessible = true }.get(setup) as Map<*, *>
            val binding = bindings["Sampler0"] ?: bindings.values.firstOrNull()
            binding?.javaClass?.getDeclaredMethod("location")?.apply { isAccessible = true }?.invoke(binding) as? Identifier
        }.getOrNull())
    }.orElse(null)

    private fun addPart(root: ModelPart, poseStack: PoseStack, material: Int) {
        val b = builder ?: return
        if (chains.size > 512) chains.clear()
        appendVisibleCubes(root, poseStack, material, b, chains.getOrPut(root) { HashMap() })
    }

    companion object {
        // ender dragon is ~600 quads, this only stops a crazy modded model
        const val MAX_QUADS = 4096
    }
}

internal fun appendVisibleCubes(
    root: ModelPart, poseStack: PoseStack, material: Int,
    mesh: MeshBuilder, chains: MutableMap<String, Array<ModelPart>>
) {
    root.visit(poseStack) { pose, path, _, cube ->
        val chain = chains.getOrPut(path) { resolveChain(root, path) }
        for (p in chain) if (!p.visible) return@visit
        if (chain.last().skipDraw) return@visit
        val m = pose.pose()
        for (polygon in cube.polygons) {
            if (!mesh.room()) return@visit
            val n = pose.transformNormal(polygon.normal(), mesh.tmp)
            mesh.beginQuad(n.x, n.y, n.z, material)
            for (v in polygon.vertices()) {
                val p = m.transformPosition(v.worldX(), v.worldY(), v.worldZ(), mesh.tmp)
                mesh.vertex(p.x, p.y, p.z, v.u(), v.v())
            }
        }
    }
}

// paths from visit() look like "/body/left_arm", or "" for the root's own cubes
private fun resolveChain(root: ModelPart, path: String): Array<ModelPart> {
    val parts = arrayListOf(root)
    var part = root
    for (name in path.split('/')) {
        if (name.isEmpty()) continue
        part = part.getChild(name)
        parts.add(part)
    }
    return parts.toTypedArray()
}

internal class MeshBuilder {
    val tmp = Vector3f()
    var quads = 0
        private set
    private var pos = FloatArray(64 * 12)
    private var uv = FloatArray(64 * 8)
    private var normal = FloatArray(64 * 3)
    private var mats = ByteArray(64)
    private var vertexInQuad = 0
    private val materials = ArrayList<EntityMaterial>()

    fun room(): Boolean = quads < EntityMeshes.MAX_QUADS

    fun material(texture: VisionTexture?, tint: Int): Int {
        val i = materials.indexOfFirst { it.texture === texture && it.tint == tint }
        if (i >= 0) return i
        if (materials.size >= 255) return materials.size - 1
        materials.add(EntityMaterial(texture, tint))
        return materials.size - 1
    }

    fun beginQuad(nx: Float, ny: Float, nz: Float, material: Int) {
        if (quads == mats.size) {
            val n = quads * 2
            pos = pos.copyOf(n * 12)
            uv = uv.copyOf(n * 8)
            normal = normal.copyOf(n * 3)
            mats = mats.copyOf(n)
        }
        normal[quads * 3] = nx
        normal[quads * 3 + 1] = ny
        normal[quads * 3 + 2] = nz
        mats[quads] = material.toByte()
        vertexInQuad = 0
        quads++
    }

    fun vertex(x: Float, y: Float, z: Float, u: Float, v: Float) {
        if (vertexInQuad >= 4) return
        val q = quads - 1
        val o = (q * 4 + vertexInQuad) * 3
        pos[o] = x
        pos[o + 1] = y
        pos[o + 2] = z
        val uvOffset = (q * 4 + vertexInQuad) * 2
        uv[uvOffset] = u
        uv[uvOffset + 1] = v
        vertexInQuad++
    }

    fun build(skyLight: Int, blockLight: Int) = EntityMesh(
        quads, pos.copyOf(quads * 12), uv.copyOf(quads * 8), normal.copyOf(quads * 3),
        mats.copyOf(quads), materials.toTypedArray(), skyLight, blockLight
    )
}
