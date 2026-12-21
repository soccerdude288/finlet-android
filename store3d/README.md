# :store3d

The Video Store's renderer. OpenGL ES 3.0 in Kotlin, no engine, no dependencies, no `:core`, no
Compose. It draws a `StoreScene` from a camera pose and decides nothing else.

## Using it

```kotlin
val store = StoreView(context)            // in Compose: AndroidView(factory = { StoreView(it) }, onRelease = { it.release() })
store.listener = object : StoreListener {
    override fun onFirstFrame() { }        // hide the spinner
    override fun onArtWanted(box: Int, width: Int) { /* load, then */ store.setArt(box, bitmapOrNull) }
    override fun onHeldSettled(box: Int) { }
    override fun onFailed(error: Throwable) { /* close the store */ }
}
store.setScene(scene)                      // any size; baked on worker threads

// Every frame, from a Choreographer or withFrameNanos callback. No allocation, no drawing if nothing changed.
store.setCamera(x, 1.55f, z, yaw, pitch)
store.setHighlight(boxIndexOrMinusOne)

store.setHeld(box, showBack = false, shift = -0.28f)   // pick up; shift leaves room for a panel
store.setHeldArt(box, frontBitmap, backBitmap)         // full-size sides, when they arrive
store.setHeld(-1)                                      // put back

store.onPause(); store.onResume(); store.release()
```

`onFailed` is the end of a view, wherever it came from: no GL config or context, a shader, memory, a
draw. The GL thread itself never throws (`GlSafety`). Put something else on screen.

`takeBake()` after the first frame gives the prepared scene; `setScene(scene, bake)` on a later view
starts from it, so a store that was let go (the player, a Detail page) is back at once; `StoreBake.of(scene)` makes one ahead of any view. A `StoreResolution` in `StoreConfig`,
kept by the host, carries the size that held the frame time to the next view. `setStill(true)`
makes cases jump instead of move (reduced motion). The app's use of all this is
`app/.../ui/store/` (`VideoStoreScreen`, `StoreDriver`, `StoreSceneAdapter`).

A box's handle is its index in `scene.boxes` (`scene.indexOfBox(id)`). Yaw conventions match the Swift
walker: yaw 0 looks along -Z, positive turns left. A shelf or case facing yaw `a` is seen square on by a
camera with yaw `a`.

A picture wider than a cover is printed across a plain sleeve with the title under it.
Cover bitmaps: any size and config, hardware bitmaps too; 256 px wide is the most a shelf can show.
They are read on a background thread, so don't recycle one after handing it over. At most 16 wait at
once; a refused one (`setArt` returns false) is asked for again.

## How it draws

- **Light** is baked into vertices and a floor light map when the scene loads (`LightRig`,
  `StoreBaker`): ceiling panels, the evening sun through openings, sign spill, contact shadows around
  every case. Fragment shaders do one or two texture reads.
- **Cases** are instanced: one buffer a frame, one draw per texture page, nearest first.
- **Covers** are ETC1 (4 bits a texel), encoded here on one background thread: 144x192 for every
  case, 288x384 for the nearest 96. 1,500 titles take about 34 MB.
  `ArtPlan` has the rules: a cover is asked for only if it would get a slot, and one that came back too
  small for a large slot is not asked for again. With the camera still nothing is asked for.
- **Resolution** changes by resizing the surface, which the display hardware scales back up. See
  `ResolutionController` for why it goes by frame intervals only.
- **Still** means no drawing at all.

## The lab

```sh
./gradlew -PwithStoreLab :storelab:assembleRelease
adb install -r store3d/lab/build/outputs/apk/release/storelab-release.apk
adb shell cmd package compile -m speed -f app.finlet.storelab
adb shell am start -n app.finlet.storelab/.LabActivity --ei boxes 800 --ez fly true
adb logcat -s StoreLab
```

Other extras are listed at the top of `LabActivity`. Titles and covers are invented.
