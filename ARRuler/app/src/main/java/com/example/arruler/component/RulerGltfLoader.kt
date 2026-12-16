package com.example.arruler.component

import androidx.xr.runtime.Session
import androidx.xr.runtime.math.Pose
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.GltfModel
import androidx.xr.scenecore.GltfModelEntity
import java.nio.file.Paths

data class RulerGltfEntities(
    val startMarker: GltfModelEntity,
    val endMarker: GltfModelEntity,
    val liveLine: GltfModelEntity,
    val finalLine: GltfModelEntity
)

class RulerGltfLoader(private val session: Session) {

    suspend fun createEntities(
        parent: Entity,
        markerAssetPath: String = "cube.glb",
        liveLineAssetPath: String = "cube_red.glb",
        finalLineAssetPath: String = "cube.glb"
    ): RulerGltfEntities {
        val markerModel = GltfModel.create(
            session = session,
            path = Paths.get("models", markerAssetPath)
        )
        val liveLineModel = runCatching {
            GltfModel.create(
                session = session,
                path = Paths.get("models", liveLineAssetPath)
            )
        }.getOrElse { markerModel }

        val finalLineModel = GltfModel.create(
            session = session,
            path = Paths.get("models", finalLineAssetPath)
        )

        val startMarker = GltfModelEntity.create(
            session = session,
            model = markerModel,
            pose = Pose.Identity,
            parent = parent
        ).apply {
            setEnabled(false)
        }

        val endMarker = GltfModelEntity.create(
            session = session,
            model = markerModel,
            pose = Pose.Identity,
            parent = parent
        ).apply {
            setEnabled(false)
        }

        val liveLine = GltfModelEntity.create(
            session = session,
            model = liveLineModel,
            pose = Pose.Identity,
            parent = parent
        ).apply {
            setEnabled(false)
        }

        val finalLine = GltfModelEntity.create(
            session = session,
            model = finalLineModel,
            pose = Pose.Identity,
            parent = parent
        ).apply {
            setEnabled(false)
        }

        return RulerGltfEntities(
            startMarker = startMarker,
            endMarker = endMarker,
            liveLine = liveLine,
            finalLine = finalLine
        )
    }
}