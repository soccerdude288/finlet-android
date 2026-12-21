/*
 * Copyright 2024 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package app.finlet.android.ui

import androidx.compose.material.icons.materialIcon
import androidx.compose.material.icons.materialPath
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * The few Material "filled" icons the TV UI needs that are not in
 * material-icons-core, copied from material-icons-extended 1.7.8 so the
 * unshrunk release APK doesn't carry the whole extended set.
 */
object FinletIcons {
    val Mic: ImageVector by lazy {
        materialIcon(name = "Filled.Mic") {
        materialPath {
            moveTo(12.0f, 14.0f)
            curveToRelative(1.66f, 0.0f, 2.99f, -1.34f, 2.99f, -3.0f)
            lineTo(15.0f, 5.0f)
            curveToRelative(0.0f, -1.66f, -1.34f, -3.0f, -3.0f, -3.0f)
            reflectiveCurveTo(9.0f, 3.34f, 9.0f, 5.0f)
            verticalLineToRelative(6.0f)
            curveToRelative(0.0f, 1.66f, 1.34f, 3.0f, 3.0f, 3.0f)
            close()
            moveTo(17.3f, 11.0f)
            curveToRelative(0.0f, 3.0f, -2.54f, 5.1f, -5.3f, 5.1f)
            reflectiveCurveTo(6.7f, 14.0f, 6.7f, 11.0f)
            lineTo(5.0f, 11.0f)
            curveToRelative(0.0f, 3.41f, 2.72f, 6.23f, 6.0f, 6.72f)
            lineTo(11.0f, 21.0f)
            horizontalLineToRelative(2.0f)
            verticalLineToRelative(-3.28f)
            curveToRelative(3.28f, -0.48f, 6.0f, -3.3f, 6.0f, -6.72f)
            horizontalLineToRelative(-1.7f)
            close()
        }
        }
    }

    /** Arrow into a tray. */
    val Download: ImageVector by lazy {
        materialIcon(name = "Filled.Download") {
            materialPath {
                moveTo(5.0f, 20.0f)
                horizontalLineToRelative(14.0f)
                verticalLineToRelative(-2.0f)
                horizontalLineTo(5.0f)
                verticalLineTo(20.0f)
                close()
                moveTo(19.0f, 9.0f)
                horizontalLineToRelative(-4.0f)
                verticalLineTo(3.0f)
                horizontalLineTo(9.0f)
                verticalLineToRelative(6.0f)
                horizontalLineTo(5.0f)
                lineToRelative(7.0f, 7.0f)
                lineTo(19.0f, 9.0f)
                close()
            }
        }
    }

    /** Tick over a tray. */
    val DownloadDone: ImageVector by lazy {
        materialIcon(name = "Filled.DownloadDone") {
            materialPath {
                moveTo(20.13f, 5.41f)
                lineTo(18.72f, 4.0f)
                lineToRelative(-9.19f, 9.19f)
                lineToRelative(-4.25f, -4.25f)
                lineToRelative(-1.41f, 1.41f)
                lineToRelative(5.66f, 5.66f)
                close()
                moveTo(5.0f, 18.0f)
                horizontalLineToRelative(14.0f)
                verticalLineToRelative(2.0f)
                horizontalLineTo(5.0f)
                close()
            }
        }
    }

    val Pause: ImageVector by lazy {
        materialIcon(name = "Filled.Pause") {
        materialPath {
            moveTo(6.0f, 19.0f)
            horizontalLineToRelative(4.0f)
            lineTo(10.0f, 5.0f)
            lineTo(6.0f, 5.0f)
            verticalLineToRelative(14.0f)
            close()
            moveTo(14.0f, 5.0f)
            verticalLineToRelative(14.0f)
            horizontalLineToRelative(4.0f)
            lineTo(18.0f, 5.0f)
            horizontalLineToRelative(-4.0f)
            close()
        }
    }
    }

    val Replay10: ImageVector by lazy {
        materialIcon(name = "Filled.Replay10") {
        materialPath {
            moveTo(11.99f, 5.0f)
            verticalLineTo(1.0f)
            lineToRelative(-5.0f, 5.0f)
            lineToRelative(5.0f, 5.0f)
            verticalLineTo(7.0f)
            curveToRelative(3.31f, 0.0f, 6.0f, 2.69f, 6.0f, 6.0f)
            reflectiveCurveToRelative(-2.69f, 6.0f, -6.0f, 6.0f)
            reflectiveCurveToRelative(-6.0f, -2.69f, -6.0f, -6.0f)
            horizontalLineToRelative(-2.0f)
            curveToRelative(0.0f, 4.42f, 3.58f, 8.0f, 8.0f, 8.0f)
            reflectiveCurveToRelative(8.0f, -3.58f, 8.0f, -8.0f)
            reflectiveCurveTo(16.41f, 5.0f, 11.99f, 5.0f)
            close()
        }
        materialPath {
            moveTo(10.89f, 16.0f)
            horizontalLineToRelative(-0.85f)
            verticalLineToRelative(-3.26f)
            lineToRelative(-1.01f, 0.31f)
            verticalLineToRelative(-0.69f)
            lineToRelative(1.77f, -0.63f)
            horizontalLineToRelative(0.09f)
            verticalLineTo(16.0f)
            close()
        }
        materialPath {
            moveTo(15.17f, 14.24f)
            curveToRelative(0.0f, 0.32f, -0.03f, 0.6f, -0.1f, 0.82f)
            reflectiveCurveToRelative(-0.17f, 0.42f, -0.29f, 0.57f)
            reflectiveCurveToRelative(-0.28f, 0.26f, -0.45f, 0.33f)
            reflectiveCurveToRelative(-0.37f, 0.1f, -0.59f, 0.1f)
            reflectiveCurveToRelative(-0.41f, -0.03f, -0.59f, -0.1f)
            reflectiveCurveToRelative(-0.33f, -0.18f, -0.46f, -0.33f)
            reflectiveCurveToRelative(-0.23f, -0.34f, -0.3f, -0.57f)
            reflectiveCurveToRelative(-0.11f, -0.5f, -0.11f, -0.82f)
            verticalLineTo(13.5f)
            curveToRelative(0.0f, -0.32f, 0.03f, -0.6f, 0.1f, -0.82f)
            reflectiveCurveToRelative(0.17f, -0.42f, 0.29f, -0.57f)
            reflectiveCurveToRelative(0.28f, -0.26f, 0.45f, -0.33f)
            reflectiveCurveToRelative(0.37f, -0.1f, 0.59f, -0.1f)
            reflectiveCurveToRelative(0.41f, 0.03f, 0.59f, 0.1f)
            curveToRelative(0.18f, 0.07f, 0.33f, 0.18f, 0.46f, 0.33f)
            reflectiveCurveToRelative(0.23f, 0.34f, 0.3f, 0.57f)
            reflectiveCurveToRelative(0.11f, 0.5f, 0.11f, 0.82f)
            verticalLineTo(14.24f)
            close()
            moveTo(14.32f, 13.38f)
            curveToRelative(0.0f, -0.19f, -0.01f, -0.35f, -0.04f, -0.48f)
            reflectiveCurveToRelative(-0.07f, -0.23f, -0.12f, -0.31f)
            reflectiveCurveToRelative(-0.11f, -0.14f, -0.19f, -0.17f)
            reflectiveCurveToRelative(-0.16f, -0.05f, -0.25f, -0.05f)
            reflectiveCurveToRelative(-0.18f, 0.02f, -0.25f, 0.05f)
            reflectiveCurveToRelative(-0.14f, 0.09f, -0.19f, 0.17f)
            reflectiveCurveToRelative(-0.09f, 0.18f, -0.12f, 0.31f)
            reflectiveCurveToRelative(-0.04f, 0.29f, -0.04f, 0.48f)
            verticalLineToRelative(0.97f)
            curveToRelative(0.0f, 0.19f, 0.01f, 0.35f, 0.04f, 0.48f)
            reflectiveCurveToRelative(0.07f, 0.24f, 0.12f, 0.32f)
            reflectiveCurveToRelative(0.11f, 0.14f, 0.19f, 0.17f)
            reflectiveCurveToRelative(0.16f, 0.05f, 0.25f, 0.05f)
            reflectiveCurveToRelative(0.18f, -0.02f, 0.25f, -0.05f)
            reflectiveCurveToRelative(0.14f, -0.09f, 0.19f, -0.17f)
            reflectiveCurveToRelative(0.09f, -0.19f, 0.11f, -0.32f)
            reflectiveCurveToRelative(0.04f, -0.29f, 0.04f, -0.48f)
            verticalLineTo(13.38f)
            close()
        }
    }
    }

    val Forward10: ImageVector by lazy {
        materialIcon(name = "Filled.Forward10") {
        materialPath {
            moveTo(18.0f, 13.0f)
            curveToRelative(0.0f, 3.31f, -2.69f, 6.0f, -6.0f, 6.0f)
            reflectiveCurveToRelative(-6.0f, -2.69f, -6.0f, -6.0f)
            reflectiveCurveToRelative(2.69f, -6.0f, 6.0f, -6.0f)
            verticalLineToRelative(4.0f)
            lineToRelative(5.0f, -5.0f)
            lineToRelative(-5.0f, -5.0f)
            verticalLineToRelative(4.0f)
            curveToRelative(-4.42f, 0.0f, -8.0f, 3.58f, -8.0f, 8.0f)
            curveToRelative(0.0f, 4.42f, 3.58f, 8.0f, 8.0f, 8.0f)
            reflectiveCurveToRelative(8.0f, -3.58f, 8.0f, -8.0f)
            horizontalLineTo(18.0f)
            close()
        }
        materialPath {
            moveTo(10.86f, 15.94f)
            lineToRelative(0.0f, -4.27f)
            lineToRelative(-0.09f, 0.0f)
            lineToRelative(-1.77f, 0.63f)
            lineToRelative(0.0f, 0.69f)
            lineToRelative(1.01f, -0.31f)
            lineToRelative(0.0f, 3.26f)
            close()
        }
        materialPath {
            moveTo(12.25f, 13.44f)
            verticalLineToRelative(0.74f)
            curveToRelative(0.0f, 1.9f, 1.31f, 1.82f, 1.44f, 1.82f)
            curveToRelative(0.14f, 0.0f, 1.44f, 0.09f, 1.44f, -1.82f)
            verticalLineToRelative(-0.74f)
            curveToRelative(0.0f, -1.9f, -1.31f, -1.82f, -1.44f, -1.82f)
            curveTo(13.55f, 11.62f, 12.25f, 11.53f, 12.25f, 13.44f)
            close()
            moveTo(14.29f, 13.32f)
            verticalLineToRelative(0.97f)
            curveToRelative(0.0f, 0.77f, -0.21f, 1.03f, -0.59f, 1.03f)
            curveToRelative(-0.38f, 0.0f, -0.6f, -0.26f, -0.6f, -1.03f)
            verticalLineToRelative(-0.97f)
            curveToRelative(0.0f, -0.75f, 0.22f, -1.01f, 0.59f, -1.01f)
            curveTo(14.07f, 12.3f, 14.29f, 12.57f, 14.29f, 13.32f)
            close()
        }
    }
    }

    val ClosedCaption: ImageVector by lazy {
        materialIcon(name = "Filled.ClosedCaption") {
        materialPath {
            moveTo(19.0f, 4.0f)
            lineTo(5.0f, 4.0f)
            curveToRelative(-1.11f, 0.0f, -2.0f, 0.9f, -2.0f, 2.0f)
            verticalLineToRelative(12.0f)
            curveToRelative(0.0f, 1.1f, 0.89f, 2.0f, 2.0f, 2.0f)
            horizontalLineToRelative(14.0f)
            curveToRelative(1.1f, 0.0f, 2.0f, -0.9f, 2.0f, -2.0f)
            lineTo(21.0f, 6.0f)
            curveToRelative(0.0f, -1.1f, -0.9f, -2.0f, -2.0f, -2.0f)
            close()
            moveTo(11.0f, 11.0f)
            lineTo(9.5f, 11.0f)
            verticalLineToRelative(-0.5f)
            horizontalLineToRelative(-2.0f)
            verticalLineToRelative(3.0f)
            horizontalLineToRelative(2.0f)
            lineTo(9.5f, 13.0f)
            lineTo(11.0f, 13.0f)
            verticalLineToRelative(1.0f)
            curveToRelative(0.0f, 0.55f, -0.45f, 1.0f, -1.0f, 1.0f)
            lineTo(7.0f, 15.0f)
            curveToRelative(-0.55f, 0.0f, -1.0f, -0.45f, -1.0f, -1.0f)
            verticalLineToRelative(-4.0f)
            curveToRelative(0.0f, -0.55f, 0.45f, -1.0f, 1.0f, -1.0f)
            horizontalLineToRelative(3.0f)
            curveToRelative(0.55f, 0.0f, 1.0f, 0.45f, 1.0f, 1.0f)
            verticalLineToRelative(1.0f)
            close()
            moveTo(18.0f, 11.0f)
            horizontalLineToRelative(-1.5f)
            verticalLineToRelative(-0.5f)
            horizontalLineToRelative(-2.0f)
            verticalLineToRelative(3.0f)
            horizontalLineToRelative(2.0f)
            lineTo(16.5f, 13.0f)
            lineTo(18.0f, 13.0f)
            verticalLineToRelative(1.0f)
            curveToRelative(0.0f, 0.55f, -0.45f, 1.0f, -1.0f, 1.0f)
            horizontalLineToRelative(-3.0f)
            curveToRelative(-0.55f, 0.0f, -1.0f, -0.45f, -1.0f, -1.0f)
            verticalLineToRelative(-4.0f)
            curveToRelative(0.0f, -0.55f, 0.45f, -1.0f, 1.0f, -1.0f)
            horizontalLineToRelative(3.0f)
            curveToRelative(0.55f, 0.0f, 1.0f, 0.45f, 1.0f, 1.0f)
            verticalLineToRelative(1.0f)
            close()
        }
    }
    }

    val Shuffle: ImageVector by lazy {
        materialIcon(name = "Filled.Shuffle") {
        materialPath {
            moveTo(10.59f, 9.17f)
            lineTo(5.41f, 4.0f)
            lineTo(4.0f, 5.41f)
            lineToRelative(5.17f, 5.17f)
            lineToRelative(1.42f, -1.41f)
            close()
            moveTo(14.5f, 4.0f)
            lineToRelative(2.04f, 2.04f)
            lineTo(4.0f, 18.59f)
            lineTo(5.41f, 20.0f)
            lineTo(17.96f, 7.46f)
            lineTo(20.0f, 9.5f)
            lineTo(20.0f, 4.0f)
            horizontalLineToRelative(-5.5f)
            close()
            moveTo(14.83f, 13.41f)
            lineToRelative(-1.41f, 1.41f)
            lineToRelative(3.13f, 3.13f)
            lineTo(14.5f, 20.0f)
            lineTo(20.0f, 20.0f)
            verticalLineToRelative(-5.5f)
            lineToRelative(-2.04f, 2.04f)
            lineToRelative(-3.13f, -3.13f)
            close()
        }
    }
    }

    val Visibility: ImageVector by lazy {
        materialIcon(name = "Filled.Visibility") {
        materialPath {
            moveTo(12.0f, 4.5f)
            curveTo(7.0f, 4.5f, 2.73f, 7.61f, 1.0f, 12.0f)
            curveToRelative(1.73f, 4.39f, 6.0f, 7.5f, 11.0f, 7.5f)
            reflectiveCurveToRelative(9.27f, -3.11f, 11.0f, -7.5f)
            curveToRelative(-1.73f, -4.39f, -6.0f, -7.5f, -11.0f, -7.5f)
            close()
            moveTo(12.0f, 17.0f)
            curveToRelative(-2.76f, 0.0f, -5.0f, -2.24f, -5.0f, -5.0f)
            reflectiveCurveToRelative(2.24f, -5.0f, 5.0f, -5.0f)
            reflectiveCurveToRelative(5.0f, 2.24f, 5.0f, 5.0f)
            reflectiveCurveToRelative(-2.24f, 5.0f, -5.0f, 5.0f)
            close()
            moveTo(12.0f, 9.0f)
            curveToRelative(-1.66f, 0.0f, -3.0f, 1.34f, -3.0f, 3.0f)
            reflectiveCurveToRelative(1.34f, 3.0f, 3.0f, 3.0f)
            reflectiveCurveToRelative(3.0f, -1.34f, 3.0f, -3.0f)
            reflectiveCurveToRelative(-1.34f, -3.0f, -3.0f, -3.0f)
            close()
        }
    }
    }

    val Tune: ImageVector by lazy {
        materialIcon(name = "Filled.Tune") {
        materialPath {
            moveTo(3.0f, 17.0f)
            verticalLineToRelative(2.0f)
            horizontalLineToRelative(6.0f)
            verticalLineToRelative(-2.0f)
            lineTo(3.0f, 17.0f)
            close()
            moveTo(3.0f, 5.0f)
            verticalLineToRelative(2.0f)
            horizontalLineToRelative(10.0f)
            lineTo(13.0f, 5.0f)
            lineTo(3.0f, 5.0f)
            close()
            moveTo(13.0f, 21.0f)
            verticalLineToRelative(-2.0f)
            horizontalLineToRelative(8.0f)
            verticalLineToRelative(-2.0f)
            horizontalLineToRelative(-8.0f)
            verticalLineToRelative(-2.0f)
            horizontalLineToRelative(-2.0f)
            verticalLineToRelative(6.0f)
            horizontalLineToRelative(2.0f)
            close()
            moveTo(7.0f, 9.0f)
            verticalLineToRelative(2.0f)
            lineTo(3.0f, 11.0f)
            verticalLineToRelative(2.0f)
            horizontalLineToRelative(4.0f)
            verticalLineToRelative(2.0f)
            horizontalLineToRelative(2.0f)
            lineTo(9.0f, 9.0f)
            lineTo(7.0f, 9.0f)
            close()
            moveTo(21.0f, 13.0f)
            verticalLineToRelative(-2.0f)
            lineTo(11.0f, 11.0f)
            verticalLineToRelative(2.0f)
            horizontalLineToRelative(10.0f)
            close()
            moveTo(15.0f, 9.0f)
            horizontalLineToRelative(2.0f)
            lineTo(17.0f, 7.0f)
            horizontalLineToRelative(4.0f)
            lineTo(21.0f, 5.0f)
            horizontalLineToRelative(-4.0f)
            lineTo(17.0f, 3.0f)
            horizontalLineToRelative(-2.0f)
            verticalLineToRelative(6.0f)
            close()
        }
    }
    }

    val Timer: ImageVector by lazy {
        materialIcon(name = "Filled.Timer") {
        materialPath {
            moveTo(9.0f, 1.0f)
            horizontalLineToRelative(6.0f)
            verticalLineToRelative(2.0f)
            horizontalLineToRelative(-6.0f)
            close()
        }
        materialPath {
            moveTo(19.03f, 7.39f)
            lineToRelative(1.42f, -1.42f)
            curveToRelative(-0.43f, -0.51f, -0.9f, -0.99f, -1.41f, -1.41f)
            lineToRelative(-1.42f, 1.42f)
            curveTo(16.07f, 4.74f, 14.12f, 4.0f, 12.0f, 4.0f)
            curveToRelative(-4.97f, 0.0f, -9.0f, 4.03f, -9.0f, 9.0f)
            curveToRelative(0.0f, 4.97f, 4.02f, 9.0f, 9.0f, 9.0f)
            reflectiveCurveToRelative(9.0f, -4.03f, 9.0f, -9.0f)
            curveTo(21.0f, 10.88f, 20.26f, 8.93f, 19.03f, 7.39f)
            close()
            moveTo(13.0f, 14.0f)
            horizontalLineToRelative(-2.0f)
            verticalLineTo(8.0f)
            horizontalLineToRelative(2.0f)
            verticalLineTo(14.0f)
            close()
        }
    }
    }

    val Speed: ImageVector by lazy {
        materialIcon(name = "Filled.Speed") {
        materialPath {
            moveTo(20.38f, 8.57f)
            lineToRelative(-1.23f, 1.85f)
            arcToRelative(8.0f, 8.0f, 0.0f, false, true, -0.22f, 7.58f)
            lineTo(5.07f, 18.0f)
            arcTo(8.0f, 8.0f, 0.0f, false, true, 15.58f, 6.85f)
            lineToRelative(1.85f, -1.23f)
            arcTo(10.0f, 10.0f, 0.0f, false, false, 3.35f, 19.0f)
            arcToRelative(2.0f, 2.0f, 0.0f, false, false, 1.72f, 1.0f)
            horizontalLineToRelative(13.85f)
            arcToRelative(2.0f, 2.0f, 0.0f, false, false, 1.74f, -1.0f)
            arcToRelative(10.0f, 10.0f, 0.0f, false, false, -0.27f, -10.44f)
            close()
            moveTo(10.59f, 15.41f)
            arcToRelative(2.0f, 2.0f, 0.0f, false, false, 2.83f, 0.0f)
            lineToRelative(5.66f, -8.49f)
            lineToRelative(-8.49f, 5.66f)
            arcToRelative(2.0f, 2.0f, 0.0f, false, false, 0.0f, 2.83f)
            close()
        }
    }
    }

    val Dns: ImageVector by lazy {
        materialIcon(name = "Filled.Dns") {
        materialPath {
            moveTo(20.0f, 13.0f)
            horizontalLineTo(4.0f)
            curveToRelative(-0.55f, 0.0f, -1.0f, 0.45f, -1.0f, 1.0f)
            verticalLineToRelative(6.0f)
            curveToRelative(0.0f, 0.55f, 0.45f, 1.0f, 1.0f, 1.0f)
            horizontalLineToRelative(16.0f)
            curveToRelative(0.55f, 0.0f, 1.0f, -0.45f, 1.0f, -1.0f)
            verticalLineToRelative(-6.0f)
            curveToRelative(0.0f, -0.55f, -0.45f, -1.0f, -1.0f, -1.0f)
            close()
            moveTo(7.0f, 19.0f)
            curveToRelative(-1.1f, 0.0f, -2.0f, -0.9f, -2.0f, -2.0f)
            reflectiveCurveToRelative(0.9f, -2.0f, 2.0f, -2.0f)
            reflectiveCurveToRelative(2.0f, 0.9f, 2.0f, 2.0f)
            reflectiveCurveToRelative(-0.9f, 2.0f, -2.0f, 2.0f)
            close()
            moveTo(20.0f, 3.0f)
            horizontalLineTo(4.0f)
            curveToRelative(-0.55f, 0.0f, -1.0f, 0.45f, -1.0f, 1.0f)
            verticalLineToRelative(6.0f)
            curveToRelative(0.0f, 0.55f, 0.45f, 1.0f, 1.0f, 1.0f)
            horizontalLineToRelative(16.0f)
            curveToRelative(0.55f, 0.0f, 1.0f, -0.45f, 1.0f, -1.0f)
            verticalLineTo(4.0f)
            curveToRelative(0.0f, -0.55f, -0.45f, -1.0f, -1.0f, -1.0f)
            close()
            moveTo(7.0f, 9.0f)
            curveToRelative(-1.1f, 0.0f, -2.0f, -0.9f, -2.0f, -2.0f)
            reflectiveCurveToRelative(0.9f, -2.0f, 2.0f, -2.0f)
            reflectiveCurveToRelative(2.0f, 0.9f, 2.0f, 2.0f)
            reflectiveCurveToRelative(-0.9f, 2.0f, -2.0f, 2.0f)
            close()
        }
    }
    }

    val ChildCare: ImageVector by lazy {
        materialIcon(name = "Filled.ChildCare") {
        materialPath {
            moveTo(14.5f, 10.5f)
            moveToRelative(-1.25f, 0.0f)
            arcToRelative(1.25f, 1.25f, 0.0f, true, true, 2.5f, 0.0f)
            arcToRelative(1.25f, 1.25f, 0.0f, true, true, -2.5f, 0.0f)
        }
        materialPath {
            moveTo(9.5f, 10.5f)
            moveToRelative(-1.25f, 0.0f)
            arcToRelative(1.25f, 1.25f, 0.0f, true, true, 2.5f, 0.0f)
            arcToRelative(1.25f, 1.25f, 0.0f, true, true, -2.5f, 0.0f)
        }
        materialPath {
            moveTo(22.94f, 12.66f)
            curveToRelative(0.04f, -0.21f, 0.06f, -0.43f, 0.06f, -0.66f)
            reflectiveCurveToRelative(-0.02f, -0.45f, -0.06f, -0.66f)
            curveToRelative(-0.25f, -1.51f, -1.36f, -2.74f, -2.81f, -3.17f)
            curveToRelative(-0.53f, -1.12f, -1.28f, -2.1f, -2.19f, -2.91f)
            curveTo(16.36f, 3.85f, 14.28f, 3.0f, 12.0f, 3.0f)
            reflectiveCurveToRelative(-4.36f, 0.85f, -5.94f, 2.26f)
            curveToRelative(-0.92f, 0.81f, -1.67f, 1.8f, -2.19f, 2.91f)
            curveToRelative(-1.45f, 0.43f, -2.56f, 1.65f, -2.81f, 3.17f)
            curveToRelative(-0.04f, 0.21f, -0.06f, 0.43f, -0.06f, 0.66f)
            reflectiveCurveToRelative(0.02f, 0.45f, 0.06f, 0.66f)
            curveToRelative(0.25f, 1.51f, 1.36f, 2.74f, 2.81f, 3.17f)
            curveToRelative(0.52f, 1.11f, 1.27f, 2.09f, 2.17f, 2.89f)
            curveTo(7.62f, 20.14f, 9.71f, 21.0f, 12.0f, 21.0f)
            reflectiveCurveToRelative(4.38f, -0.86f, 5.97f, -2.28f)
            curveToRelative(0.9f, -0.8f, 1.65f, -1.79f, 2.17f, -2.89f)
            curveToRelative(1.44f, -0.43f, 2.55f, -1.65f, 2.8f, -3.17f)
            close()
            moveTo(19.0f, 14.0f)
            curveToRelative(-0.1f, 0.0f, -0.19f, -0.02f, -0.29f, -0.03f)
            curveToRelative(-0.2f, 0.67f, -0.49f, 1.29f, -0.86f, 1.86f)
            curveTo(16.6f, 17.74f, 14.45f, 19.0f, 12.0f, 19.0f)
            reflectiveCurveToRelative(-4.6f, -1.26f, -5.85f, -3.17f)
            curveToRelative(-0.37f, -0.57f, -0.66f, -1.19f, -0.86f, -1.86f)
            curveToRelative(-0.1f, 0.01f, -0.19f, 0.03f, -0.29f, 0.03f)
            curveToRelative(-1.1f, 0.0f, -2.0f, -0.9f, -2.0f, -2.0f)
            reflectiveCurveToRelative(0.9f, -2.0f, 2.0f, -2.0f)
            curveToRelative(0.1f, 0.0f, 0.19f, 0.02f, 0.29f, 0.03f)
            curveToRelative(0.2f, -0.67f, 0.49f, -1.29f, 0.86f, -1.86f)
            curveTo(7.4f, 6.26f, 9.55f, 5.0f, 12.0f, 5.0f)
            reflectiveCurveToRelative(4.6f, 1.26f, 5.85f, 3.17f)
            curveToRelative(0.37f, 0.57f, 0.66f, 1.19f, 0.86f, 1.86f)
            curveToRelative(0.1f, -0.01f, 0.19f, -0.03f, 0.29f, -0.03f)
            curveToRelative(1.1f, 0.0f, 2.0f, 0.9f, 2.0f, 2.0f)
            reflectiveCurveToRelative(-0.9f, 2.0f, -2.0f, 2.0f)
            close()
            moveTo(7.5f, 14.0f)
            curveToRelative(0.76f, 1.77f, 2.49f, 3.0f, 4.5f, 3.0f)
            reflectiveCurveToRelative(3.74f, -1.23f, 4.5f, -3.0f)
            horizontalLineToRelative(-9.0f)
            close()
        }
    }
    }

    val Audiotrack: ImageVector by lazy {
        materialIcon(name = "Filled.Audiotrack") {
        materialPath {
            moveTo(12.0f, 3.0f)
            verticalLineToRelative(9.28f)
            curveToRelative(-0.47f, -0.17f, -0.97f, -0.28f, -1.5f, -0.28f)
            curveTo(8.01f, 12.0f, 6.0f, 14.01f, 6.0f, 16.5f)
            reflectiveCurveTo(8.01f, 21.0f, 10.5f, 21.0f)
            curveToRelative(2.31f, 0.0f, 4.2f, -1.75f, 4.45f, -4.0f)
            horizontalLineTo(15.0f)
            verticalLineTo(6.0f)
            horizontalLineToRelative(4.0f)
            verticalLineTo(3.0f)
            horizontalLineToRelative(-7.0f)
            close()
        }
    }
    }

    val Logout: ImageVector by lazy {
        materialIcon(name = "Filled.Logout") {
        materialPath {
            moveTo(17.0f, 7.0f)
            lineToRelative(-1.41f, 1.41f)
            lineTo(18.17f, 11.0f)
            horizontalLineTo(8.0f)
            verticalLineToRelative(2.0f)
            horizontalLineToRelative(10.17f)
            lineToRelative(-2.58f, 2.58f)
            lineTo(17.0f, 17.0f)
            lineToRelative(5.0f, -5.0f)
            close()
            moveTo(4.0f, 5.0f)
            horizontalLineToRelative(8.0f)
            verticalLineTo(3.0f)
            horizontalLineTo(4.0f)
            curveToRelative(-1.1f, 0.0f, -2.0f, 0.9f, -2.0f, 2.0f)
            verticalLineToRelative(14.0f)
            curveToRelative(0.0f, 1.1f, 0.9f, 2.0f, 2.0f, 2.0f)
            horizontalLineToRelative(8.0f)
            verticalLineToRelative(-2.0f)
            horizontalLineTo(4.0f)
            verticalLineTo(5.0f)
            close()
        }
    }
    }

    val VideoLibrary: ImageVector by lazy {
        materialIcon(name = "Filled.VideoLibrary") {
        materialPath {
            moveTo(4.0f, 6.0f)
            lineTo(2.0f, 6.0f)
            verticalLineToRelative(14.0f)
            curveToRelative(0.0f, 1.1f, 0.9f, 2.0f, 2.0f, 2.0f)
            horizontalLineToRelative(14.0f)
            verticalLineToRelative(-2.0f)
            lineTo(4.0f, 20.0f)
            lineTo(4.0f, 6.0f)
            close()
            moveTo(20.0f, 2.0f)
            lineTo(8.0f, 2.0f)
            curveToRelative(-1.1f, 0.0f, -2.0f, 0.9f, -2.0f, 2.0f)
            verticalLineToRelative(12.0f)
            curveToRelative(0.0f, 1.1f, 0.9f, 2.0f, 2.0f, 2.0f)
            horizontalLineToRelative(12.0f)
            curveToRelative(1.1f, 0.0f, 2.0f, -0.9f, 2.0f, -2.0f)
            lineTo(22.0f, 4.0f)
            curveToRelative(0.0f, -1.1f, -0.9f, -2.0f, -2.0f, -2.0f)
            close()
            moveTo(12.0f, 14.5f)
            verticalLineToRelative(-9.0f)
            lineToRelative(6.0f, 4.5f)
            lineToRelative(-6.0f, 4.5f)
            close()
        }
    }
    }

    val Backspace: ImageVector by lazy {
        materialIcon(name = "Filled.Backspace") {
        materialPath {
            moveTo(22.0f, 3.0f)
            lineTo(7.0f, 3.0f)
            curveToRelative(-0.69f, 0.0f, -1.23f, 0.35f, -1.59f, 0.88f)
            lineTo(0.0f, 12.0f)
            lineToRelative(5.41f, 8.11f)
            curveToRelative(0.36f, 0.53f, 0.9f, 0.89f, 1.59f, 0.89f)
            horizontalLineToRelative(15.0f)
            curveToRelative(1.1f, 0.0f, 2.0f, -0.9f, 2.0f, -2.0f)
            lineTo(24.0f, 5.0f)
            curveToRelative(0.0f, -1.1f, -0.9f, -2.0f, -2.0f, -2.0f)
            close()
            moveTo(19.0f, 15.59f)
            lineTo(17.59f, 17.0f)
            lineTo(14.0f, 13.41f)
            lineTo(10.41f, 17.0f)
            lineTo(9.0f, 15.59f)
            lineTo(12.59f, 12.0f)
            lineTo(9.0f, 8.41f)
            lineTo(10.41f, 7.0f)
            lineTo(14.0f, 10.59f)
            lineTo(17.59f, 7.0f)
            lineTo(19.0f, 8.41f)
            lineTo(15.41f, 12.0f)
            lineTo(19.0f, 15.59f)
            close()
        }
    }
    }

    val History: ImageVector by lazy {
        materialIcon(name = "Filled.History") {
        materialPath {
            moveTo(13.0f, 3.0f)
            curveToRelative(-4.97f, 0.0f, -9.0f, 4.03f, -9.0f, 9.0f)
            lineTo(1.0f, 12.0f)
            lineToRelative(3.89f, 3.89f)
            lineToRelative(0.07f, 0.14f)
            lineTo(9.0f, 12.0f)
            lineTo(6.0f, 12.0f)
            curveToRelative(0.0f, -3.87f, 3.13f, -7.0f, 7.0f, -7.0f)
            reflectiveCurveToRelative(7.0f, 3.13f, 7.0f, 7.0f)
            reflectiveCurveToRelative(-3.13f, 7.0f, -7.0f, 7.0f)
            curveToRelative(-1.93f, 0.0f, -3.68f, -0.79f, -4.94f, -2.06f)
            lineToRelative(-1.42f, 1.42f)
            curveTo(8.27f, 19.99f, 10.51f, 21.0f, 13.0f, 21.0f)
            curveToRelative(4.97f, 0.0f, 9.0f, -4.03f, 9.0f, -9.0f)
            reflectiveCurveToRelative(-4.03f, -9.0f, -9.0f, -9.0f)
            close()
            moveTo(12.0f, 8.0f)
            verticalLineToRelative(5.0f)
            lineToRelative(4.28f, 2.54f)
            lineToRelative(0.72f, -1.21f)
            lineToRelative(-3.5f, -2.08f)
            lineTo(13.5f, 8.0f)
            lineTo(12.0f, 8.0f)
            close()
        }
    }
    }

    val SwitchAccount: ImageVector by lazy {
        materialIcon(name = "Filled.SwitchAccount") {
        materialPath {
            moveTo(4.0f, 6.0f)
            lineTo(2.0f, 6.0f)
            verticalLineToRelative(14.0f)
            curveToRelative(0.0f, 1.1f, 0.9f, 2.0f, 2.0f, 2.0f)
            horizontalLineToRelative(14.0f)
            verticalLineToRelative(-2.0f)
            lineTo(4.0f, 20.0f)
            lineTo(4.0f, 6.0f)
            close()
            moveTo(20.0f, 2.0f)
            lineTo(8.0f, 2.0f)
            curveToRelative(-1.1f, 0.0f, -2.0f, 0.9f, -2.0f, 2.0f)
            verticalLineToRelative(12.0f)
            curveToRelative(0.0f, 1.1f, 0.9f, 2.0f, 2.0f, 2.0f)
            horizontalLineToRelative(12.0f)
            curveToRelative(1.1f, 0.0f, 2.0f, -0.9f, 2.0f, -2.0f)
            lineTo(22.0f, 4.0f)
            curveToRelative(0.0f, -1.1f, -0.9f, -2.0f, -2.0f, -2.0f)
            close()
            moveTo(14.0f, 4.0f)
            curveToRelative(1.66f, 0.0f, 3.0f, 1.34f, 3.0f, 3.0f)
            reflectiveCurveToRelative(-1.34f, 3.0f, -3.0f, 3.0f)
            reflectiveCurveToRelative(-3.0f, -1.34f, -3.0f, -3.0f)
            reflectiveCurveToRelative(1.34f, -3.0f, 3.0f, -3.0f)
            close()
            moveTo(20.0f, 16.0f)
            lineTo(8.0f, 16.0f)
            verticalLineToRelative(-1.5f)
            curveToRelative(0.0f, -1.99f, 4.0f, -3.0f, 6.0f, -3.0f)
            reflectiveCurveToRelative(6.0f, 1.01f, 6.0f, 3.0f)
            lineTo(20.0f, 16.0f)
            close()
        }
    }
    }

    val Movie: ImageVector by lazy {
        materialIcon(name = "Filled.Movie") {
        materialPath {
            moveTo(18.0f, 4.0f)
            lineToRelative(2.0f, 4.0f)
            horizontalLineToRelative(-3.0f)
            lineToRelative(-2.0f, -4.0f)
            horizontalLineToRelative(-2.0f)
            lineToRelative(2.0f, 4.0f)
            horizontalLineToRelative(-3.0f)
            lineToRelative(-2.0f, -4.0f)
            horizontalLineTo(8.0f)
            lineToRelative(2.0f, 4.0f)
            horizontalLineTo(7.0f)
            lineTo(5.0f, 4.0f)
            horizontalLineTo(4.0f)
            curveToRelative(-1.1f, 0.0f, -1.99f, 0.9f, -1.99f, 2.0f)
            lineTo(2.0f, 18.0f)
            curveToRelative(0.0f, 1.1f, 0.9f, 2.0f, 2.0f, 2.0f)
            horizontalLineToRelative(16.0f)
            curveToRelative(1.1f, 0.0f, 2.0f, -0.9f, 2.0f, -2.0f)
            verticalLineTo(4.0f)
            horizontalLineToRelative(-4.0f)
            close()
        }
    }
    }
}
