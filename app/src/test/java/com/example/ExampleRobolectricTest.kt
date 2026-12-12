package com.example

import android.content.Context
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.example.engine.CropBounds
import com.example.engine.ExportEngine
import com.example.engine.ExportFormat
import com.example.engine.ExportOptions
import com.example.engine.ExportPreset
import com.example.engine.SpatialMeshProcessor
import com.example.engine.SpatialPoint
import com.example.engine.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @Test
    fun readAppNameFromContext() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("LidarForge 3D", appName)
    }

    @Test
    fun meshProcessingCropAndAllFiveExportsWork() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val corners = listOf(
            Vec3(-2f, 0f, -1.5f),
            Vec3(2f, 0f, -1.5f),
            Vec3(2f, 0f, 1.5f),
            Vec3(-2f, 0f, 1.5f)
        )
        val rawPoints = listOf(
            SpatialPoint(0f, 0.5f, -1.4f, Color.rgb(180, 190, 200), SpatialPoint.SURFACE_WALL),
            SpatialPoint(0.2f, 0.8f, -1.4f, Color.rgb(175, 185, 195), SpatialPoint.SURFACE_WALL),
            SpatialPoint(0.1f, 0.0f, 0.2f, Color.rgb(90, 110, 130), SpatialPoint.SURFACE_FLOOR)
        )

        // Binary round-trip test
        val tmpFile = File(context.cacheDir, "test_room.lfg")
        SpatialMeshProcessor.writeScanBinary(tmpFile, rawPoints, corners, 2.6f)
        val pkg = SpatialMeshProcessor.readScanBinary(tmpFile, voxelSizeCm = 12, smoothSurface = true)
        tmpFile.delete()

        assertTrue("Expected vertices > 0", pkg.mesh.vertexCount > 20)
        assertTrue("Expected triangles > 0", pkg.mesh.triangleCount > 20)

        // Crop box slicing reduces vertex count
        val cropped = SpatialMeshProcessor.applyCrop(pkg.mesh, CropBounds(0.1f, 0.9f, 0f, 0.8f, 0.1f, 0.9f))
        assertTrue("Cropped mesh should retain vertices", cropped.vertexCount > 0)
        assertTrue("Cropped mesh should have fewer vertices", cropped.vertexCount < pkg.mesh.vertexCount)

        // 1. OBJ (Bryce 3D Y-Up)
        val objOut = ByteArrayOutputStream()
        ExportEngine.export(pkg.mesh, ExportFormat.OBJ, ExportOptions(preset = ExportPreset.BRYCE_3D), "Studio Room", objOut)
        val objStr = objOut.toString(Charsets.UTF_8.name())
        assertTrue(objStr.contains("v "))
        assertTrue(objStr.contains("vn "))
        assertTrue(objStr.contains("f "))

        // 2. GLB 2.0 (Blender Z-Up)
        val glbOut = ByteArrayOutputStream()
        ExportEngine.export(pkg.mesh, ExportFormat.GLB, ExportOptions(preset = ExportPreset.BLENDER), "Studio Room", glbOut)
        val glbBytes = glbOut.toByteArray()
        assertTrue(glbBytes.size > 64)
        val glbHeader = ByteBuffer.wrap(glbBytes, 0, 12).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x46546C67, glbHeader.int) // "glTF"
        assertEquals(2, glbHeader.int)          // version 2
        assertEquals(glbBytes.size, glbHeader.int)

        // 3. PLY
        val plyOut = ByteArrayOutputStream()
        ExportEngine.export(pkg.mesh, ExportFormat.PLY, ExportOptions(preset = ExportPreset.BLENDER), "Studio Room", plyOut)
        val plyStr = plyOut.toString(Charsets.UTF_8.name())
        assertTrue(plyStr.startsWith("ply\n"))
        assertTrue(plyStr.contains("element vertex ${pkg.mesh.vertexCount}"))

        // 4. Bryce Terrain Heightmap PNG
        val pngOut = ByteArrayOutputStream()
        ExportEngine.export(pkg.mesh, ExportFormat.HEIGHTMAP_PNG, ExportOptions(preset = ExportPreset.BRYCE_3D, heightmapResolution = 128), "Studio Room", pngOut)
        val pngBytes = pngOut.toByteArray()
        assertTrue(pngBytes.size > 100)
        // PNG magic signature: 0x89 0x50 0x4E 0x47
        assertEquals(0x89.toByte(), pngBytes[0])
        assertEquals(0x50.toByte(), pngBytes[1])
        assertEquals(0x4E.toByte(), pngBytes[2])
        assertEquals(0x47.toByte(), pngBytes[3])

        // 5. Binary STL
        val stlOut = ByteArrayOutputStream()
        ExportEngine.export(pkg.mesh, ExportFormat.STL, ExportOptions(preset = ExportPreset.BLENDER), "Studio Room", stlOut)
        val stlBytes = stlOut.toByteArray()
        assertEquals(84 + pkg.mesh.triangleCount * 50, stlBytes.size)
    }

    @Test
    fun liveMeshAccumulatorWeldsConnectedSurfacesAndPersistsLfg2() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val accumulator = com.example.scanner.LiveMeshAccumulator(weldVoxelMeters = 0.05f)

        // Simulate a 4x4 connected wall depth patch (9 quads = 18 triangles)
        val verts = ArrayList<SpatialPoint>()
        for (r in 0 until 4) {
            for (c in 0 until 4) {
                verts.add(
                    SpatialPoint(
                        x = c * 0.20f,
                        y = r * 0.20f,
                        z = -2.0f,
                        argb = Color.rgb(180 + c * 10, 170 + r * 10, 160),
                        surfaceType = SpatialPoint.SURFACE_WALL
                    )
                )
            }
        }
        val tris = ArrayList<Int>()
        for (r in 0 until 3) {
            for (c in 0 until 3) {
                val i00 = r * 4 + c
                val i10 = r * 4 + (c + 1)
                val i11 = (r + 1) * 4 + (c + 1)
                val i01 = (r + 1) * 4 + c
                tris.add(i00); tris.add(i11); tris.add(i10)
                tris.add(i00); tris.add(i01); tris.add(i11)
            }
        }

        val stats = accumulator.ingestPatch(com.example.scanner.CapturedMeshPatch(verts, tris.toIntArray()))
        assertEquals(16, stats.vertexCount)
        assertEquals(18, stats.triangleCount)

        // Second overlapping pass over same wall should weld/refine, NOT duplicate triangles
        val stats2 = accumulator.ingestPatch(com.example.scanner.CapturedMeshPatch(verts, tris.toIntArray()))
        assertEquals(16, stats2.vertexCount)
        assertEquals(18, stats2.triangleCount)

        // GL snapshot for 60fps OpenGL live mesh painting must have matching triangles & edges
        val glSnap = accumulator.snapshotForGl()
        assertEquals(16, glSnap.vertexCount)
        assertEquals(18, glSnap.triangleCount)
        assertTrue(glSnap.edgeIndices.size >= 30)

        // LFG2 binary round-trip preserves real surface triangles into Studio & exports
        val (pts, capturedTris) = accumulator.exportPointsAndTriangles()
        val tmp = File(context.cacheDir, "test_polycam_wall.lfg")
        SpatialMeshProcessor.writeScanBinary(tmp, pts, emptyList(), 2.6f, capturedTris)
        val loaded = SpatialMeshProcessor.readScanBinary(tmp, voxelSizeCm = 6, smoothSurface = true)
        tmp.delete()

        assertEquals(18, loaded.capturedTriangles.size / 3)
        assertEquals(16, loaded.mesh.vertexCount)
        assertEquals(18, loaded.mesh.triangleCount)

        // Zero-copy wireframe edge projection for CameraX HUD must project wall edges into normalized viewport
        val projectedEdges = accumulator.projectWireframeEdges(
            eye = Vec3(0.3f, 0.3f, 0f),
            fwd = Vec3(0f, 0f, -1f),
            right = Vec3(1f, 0f, 0f),
            up = Vec3(0f, 1f, 0f),
            tanHalfFovH = 0.58f,
            tanHalfFovV = 0.78f
        )
        assertTrue("Expected projected wireframe edges in viewport", projectedEdges.isNotEmpty())
        assertTrue(projectedEdges.all { it.x0 in -0.2f..1.2f && it.x1 in -0.2f..1.2f })
    }

    @Test
    fun glbJsonIsValidWithAndWithoutColorsAndObjUsesCustomMtlName() {
        val corners = listOf(
            Vec3(-1.5f, 0f, -1.5f),
            Vec3(1.5f, 0f, -1.5f),
            Vec3(1.5f, 0f, 1.5f),
            Vec3(-1.5f, 0f, 1.5f)
        )
        val mesh = SpatialMeshProcessor.buildMesh(emptyList(), corners, 2.4f, 12, false)

        // 1. GLB with vertex colors + tricky title characters (quotes, backslash, newline)
        val trickyTitle = "Living \"Room\" \\ Floor\n#1"
        val glbWithColors = ByteArrayOutputStream()
        ExportEngine.export(
            mesh,
            ExportFormat.GLB,
            ExportOptions(preset = ExportPreset.BLENDER, includeVertexColors = true),
            trickyTitle,
            glbWithColors
        )
        val jsonWithColors = extractGlbJson(glbWithColors.toByteArray())
        assertEquals(4, jsonWithColors.getJSONArray("accessors").length())
        assertEquals(4, jsonWithColors.getJSONArray("bufferViews").length())
        val attrsWithColors = jsonWithColors.getJSONArray("meshes").getJSONObject(0)
            .getJSONArray("primitives").getJSONObject(0).getJSONObject("attributes")
        assertTrue(attrsWithColors.has("COLOR_0"))

        // 2. GLB without vertex colors must omit COLOR_0 and shrink accessors/bufferViews to 3
        val glbNoColors = ByteArrayOutputStream()
        ExportEngine.export(
            mesh,
            ExportFormat.GLB,
            ExportOptions(preset = ExportPreset.BLENDER, includeVertexColors = false),
            trickyTitle,
            glbNoColors
        )
        val jsonNoColors = extractGlbJson(glbNoColors.toByteArray())
        assertEquals(3, jsonNoColors.getJSONArray("accessors").length())
        assertEquals(3, jsonNoColors.getJSONArray("bufferViews").length())
        val attrsNoColors = jsonNoColors.getJSONArray("meshes").getJSONObject(0)
            .getJSONArray("primitives").getJSONObject(0).getJSONObject("attributes")
        assertTrue(!attrsNoColors.has("COLOR_0"))
        assertEquals(2, jsonNoColors.getJSONArray("meshes").getJSONObject(0)
            .getJSONArray("primitives").getJSONObject(0).getInt("indices"))

        // 3. OBJ custom mtllib filename matches companion .mtl file
        val objOut = ByteArrayOutputStream()
        ExportEngine.writeObj(
            mesh,
            ExportOptions(preset = ExportPreset.BRYCE_3D),
            "Kitchen",
            objOut,
            mtlFileName = "kitchen_bryce.mtl"
        )
        val objText = objOut.toString(Charsets.UTF_8.name())
        assertTrue(objText.contains("mtllib kitchen_bryce.mtl"))
    }

    private fun extractGlbJson(glbBytes: ByteArray): org.json.JSONObject {
        val header = ByteBuffer.wrap(glbBytes, 0, 20).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x46546C67, header.int) // "glTF"
        assertEquals(2, header.int)
        assertEquals(glbBytes.size, header.int)
        val jsonChunkLen = header.int
        assertEquals(0x4E4F534A, header.int) // "JSON"
        val jsonText = String(glbBytes, 20, jsonChunkLen, Charsets.UTF_8).trim()
        return org.json.JSONObject(jsonText)
    }
}
