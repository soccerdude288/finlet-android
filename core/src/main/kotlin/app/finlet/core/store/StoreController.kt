package app.finlet.core.store

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The D-pad Video Store as a state machine. Feed it keys and time; read the
 * camera, the highlighted or held box, the mode, and events.
 *
 * Time runs in fixed ticks of [TICK] with the camera interpolated between
 * them, so the same keys at the same moments land in the same place at any
 * frame rate. A step that is tiny, huge, negative or not a number is safe:
 * tiny ones add up, and one frame never advances more than [MAX_FRAME].
 *
 * Not thread-safe: call everything from one thread. [update] allocates nothing
 * unless something happens.
 *
 * WALK: a tapped Up/Down is one step of [STEP] metres and a tapped Left/Right
 * turns to the next 15° mark; held, both speed up smoothly. In an aisle the
 * heading straightens as you walk, and a shelf end you walk into is stepped
 * round.
 */
class StoreController(
    private val store: VideoStore,
    private val comfort: StoreComfort = StoreComfort(),
    /** Where the visit starts; null is the layout's spawn. */
    start: ScenePose? = null,
) {
    private val world = store.world
    private val shelves = store.shelves

    /** This frame's camera. Read it after [update]. */
    val camera = CameraPose()

    /** The box off its shelf this frame. Read it after [update]. */
    val held = HeldBox()

    var mode = StoreMode.WALK
        private set

    /** Slot index of the box in front (WALK), selected (BROWSE) or in hand (INSPECT); -1 for none. */
    val focusedSlot: Int
        get() = when (effectiveMode) {
            StoreMode.BROWSE, StoreMode.INSPECT -> selected
            StoreMode.WALK -> highlighted
            else -> -1
        }

    val focusedItemId: String? get() = idOf(focusedSlot)

    /** INSPECT: the action OK will do. */
    var action = StoreAction.PLAY
        private set

    /** INSPECT: the back cover is (being turned) to the viewer. */
    var showingBack = false
        private set

    /** DIRECTORY: index into [VideoStore.directory]. */
    var directoryIndex = 0
        private set

    /** 0 = clear, 1 = black. */
    var fade = 0f
        private set

    /** Nothing is moving and no key is down: the next frame would look the same. */
    val isIdle: Boolean
        get() = mode != StoreMode.TRAVEL && fade == 0f && !anyKeyDown() && speed == 0f && turnSpeed == 0f &&
            stepLeft == 0f && turnLeft == 0f && allAtRest() && sameAsPrevious() && !(highlightStale && mode == StoreMode.WALK)

    private val walker = Walker(
        start?.position?.x ?: store.blueprint.layout.spawnPosition.x,
        start?.position?.z ?: store.blueprint.layout.spawnPosition.z,
        start?.yaw ?: store.blueprint.layout.spawnYaw,
    )
    private var returnMode = StoreMode.WALK
    private var highlighted = -1
    private var selected = -1
    private var rowY = 0f
    private var column = 0f

    // Keys
    private val keyDown = BooleanArray(4)
    private var walkDir = 0
    private var walkHeldFor = 0f
    private var turnDir = 0
    private var turnHeldFor = 0f
    private var repeatKey: StoreKey? = null
    private var repeatIn = 0f
    private var repeatCount = 0

    // Walking
    private var speed = 0f
    private var stepLeft = 0f
    private var stepDir = 0
    private var turnSpeed = 0f
    private var turnLeft = 0f
    private var turnLeftDir = 0
    private var settleAfterTurn = false
    private var blockedFor = 0f
    private var bumpSent = false
    private var sidestepDir = 0
    private var sidestepLeft = 0f

    // Camera offsets from the pose the mode asks for, easing to zero, then the
    // box in hand and how far it is turned.
    private val springs = Array(SPRINGS) { Spring() }
    private var glide = GLIDE_STEP
    private var heldSlot = -1

    /** The visitor has moved since the highlight was last picked. */
    private var highlightStale = false

    // Travel
    private var travelSection: SectionStop? = null
    private var path = FloatArray(0)
    private var pathLength = 0f
    private var pathAt = 0f
    private var pathSpeed = 0f
    private var travelTime = 0f
    private var travelFading = false
    private var fadeIn = true

    // Clock and interpolation
    private var clock = 0.0
    private var ticks = 0
    private val current = FloatArray(POSE)
    private val previous = FloatArray(POSE)

    private val events = ArrayDeque<StoreEvent>()

    init {
        refreshHighlight()
        events.clear()
        writePose(current)
        current.copyInto(previous)
        publish()
    }

    /** The oldest unread event, or null. */
    fun pollEvent(): StoreEvent? = events.removeFirstOrNull()

    val highlightedItemId: String? get() = idOf(highlighted)
    val selectedItemId: String? get() = idOf(selected)
    val walkerX: Float get() = walker.x
    val walkerZ: Float get() = walker.z
    val walkerYaw: Float get() = walker.yaw

    // Input

    /**
     * A direction went down. Pass only a real key-down, never the system's key
     * repeats: a mode change lets go of held keys, and a repeat after it would
     * count as a new press.
     */
    fun press(key: StoreKey) {
        if (keyDown[key.ordinal]) return
        keyDown[key.ordinal] = true
        startRepeat(key)
        when (mode) {
            StoreMode.WALK -> pressWalk(key)
            StoreMode.BROWSE -> moveSelection(key, repeated = false)
            StoreMode.INSPECT -> pressInspect(key)
            StoreMode.DIRECTORY -> moveDirectory(key)
            StoreMode.TRAVEL -> cancelTravel()
        }
    }

    fun release(key: StoreKey) {
        if (!keyDown[key.ordinal]) return
        keyDown[key.ordinal] = false
        if (repeatKey == key) repeatKey = null
        if (mode == StoreMode.WALK) refreshWalkKeys()
    }

    /** Focus lost, the app paused, a dialog opened: no key is down any more. */
    fun releaseAll() {
        keyDown.fill(false)
        repeatKey = null
        refreshWalkKeys()
    }

    /** OK, as a short press. */
    fun ok() {
        when (mode) {
            StoreMode.WALK -> if (highlighted >= 0) enterBrowse(highlighted) else openDirectory()
            StoreMode.BROWSE -> pickUp()
            StoreMode.INSPECT -> idOf(selected)?.let {
                emit(if (action == StoreAction.PLAY) StoreEvent.Play(it) else StoreEvent.OpenDetails(it))
            }
            StoreMode.DIRECTORY -> store.directory.getOrNull(directoryIndex)?.let { travelTo(it.section) }
            StoreMode.TRAVEL -> hurryTravel()
        }
    }

    /** OK held: the section directory, from WALK or BROWSE. */
    fun longOk() {
        if (mode == StoreMode.WALK || mode == StoreMode.BROWSE) openDirectory()
    }

    fun back() {
        when (mode) {
            StoreMode.WALK -> {
                stopWalking()
                emit(StoreEvent.LeaveStore)
            }
            StoreMode.BROWSE -> leaveBrowse()
            StoreMode.INSPECT -> putBack()
            StoreMode.DIRECTORY -> changeMode(returnMode)
            StoreMode.TRAVEL -> cancelTravel()
        }
    }

    /** The remote's Play key: plays the box in front, selected or in hand. */
    fun play() {
        if (mode == StoreMode.DIRECTORY || mode == StoreMode.TRAVEL) return
        focusedItemId?.let { emit(StoreEvent.Play(it)) }
    }

    /** Opens the section list. Does nothing in a store with no sections. */
    fun openDirectory() {
        if (store.directory.isEmpty() || mode == StoreMode.INSPECT || mode == StoreMode.TRAVEL) return
        if (mode == StoreMode.DIRECTORY) return
        returnMode = mode
        stopWalking()
        directoryIndex = nearestDirectoryIndex()
        changeMode(StoreMode.DIRECTORY)
    }

    /** For a pointer or a screen reader that focuses an entry directly. */
    fun selectDirectory(index: Int) {
        if (mode != StoreMode.DIRECTORY || index !in store.directory.indices || index == directoryIndex) return
        directoryIndex = index
        emit(StoreEvent.DirectoryMoved(index))
    }

    /** Takes the visitor to a section's first box. False when the store has no such section. */
    fun travelTo(section: StoreSection, style: TravelStyle = TravelStyle.AUTO): Boolean {
        val stop = store.directory.firstOrNull { it.section == section } ?: return false
        dropHeldBox()
        stopWalking()
        val route = if (comfort.reduceMotion || style == TravelStyle.FADED) null else store.route(walker.x, walker.z, stop)
        val length = route?.let { pathLength(it) } ?: 0f
        val walked = route != null && (style == TravelStyle.WALKED || length <= WALKED_LIMIT)
        travelSection = stop
        path = if (walked) route!! else FloatArray(0)
        pathLength = if (walked) length else 0f
        pathAt = 0f
        pathSpeed = 0f
        travelTime = 0f
        travelFading = !walked
        fadeIn = walked
        // A visitor who was browsing already stands at the selected box.
        rebase(GLIDE_MODE) {
            selected = -1
            changeMode(StoreMode.TRAVEL)
        }
        emit(StoreEvent.TravelStarted(section, if (walked) TravelStyle.WALKED else TravelStyle.FADED))
        return true
    }

    /**
     * Stands in front of a title and selects it, with no travel: for the list
     * form, or to come back to a title. False when it is not on a shelf.
     */
    fun jumpTo(itemId: String): Boolean {
        val slot = world.slotIndex(itemId)
        if (slot < 0) return false
        dropHeldBox()
        stopWalking()
        travelSection = null
        fade = 0f
        fadeIn = true
        select(slot)
        standAtSelection()
        for (i in 0 until OFFSETS) springs[i].snap(0f)
        changeMode(StoreMode.BROWSE)
        writePose(current)
        current.copyInto(previous)
        publish()
        return true
    }

    // Time

    /** Advances by [dtSeconds] and refreshes [camera] and [held]. */
    fun update(dtSeconds: Float) {
        if (dtSeconds > 0f) clock += min(dtSeconds, MAX_FRAME).toDouble()
        while (clock + CLOCK_SLACK >= TICK_D) {
            clock -= TICK_D
            current.copyInto(previous)
            tick()
            writePose(current)
        }
        publish()
    }

    private fun tick() {
        ticks = (ticks + 1) % FOCUS_EVERY
        tickRepeat()
        when (mode) {
            StoreMode.WALK -> tickWalk()
            StoreMode.TRAVEL -> tickTravel()
            else -> Unit
        }
        if (mode == StoreMode.WALK && ticks == 0) refreshHighlight()
        tickFade()
        val decay = if (glide == GLIDE_STEP) DECAY_STEP else DECAY_MODE
        for (i in 0 until OFFSETS) springs[i].step(glide, decay, TICK)
        springs[HELD].step(HAND_OMEGA, DECAY_HAND, TICK)
        springs[TURN].step(TURN_OMEGA, DECAY_TURN, TICK)
        if (heldSlot >= 0 && springs[HELD].target == 0f && springs[HELD].atRest) dropHeldBox()
    }

    // WALK

    private fun pressWalk(key: StoreKey) {
        when (key) {
            StoreKey.UP, StoreKey.DOWN -> {
                val dir = if (key == StoreKey.UP) 1 else -1
                stepLeft = if (stepDir == dir) min(stepLeft + STEP, STEP * 3) else STEP
                stepDir = dir
                walkDir = dir
                walkHeldFor = 0f
            }
            StoreKey.LEFT, StoreKey.RIGHT -> {
                val dir = if (key == StoreKey.LEFT) 1 else -1
                turnLeft =
                    if (turnLeftDir == dir && turnLeft > 0f) min(turnLeft + TURN_STEP, TURN_STEP * 6)
                    else toNextMark(dir)
                turnLeftDir = dir
                turnDir = dir
                turnHeldFor = 0f
                settleAfterTurn = false
            }
        }
    }

    /** After a release: the other key of a pair may still be down. */
    private fun refreshWalkKeys() {
        val up = keyDown[StoreKey.UP.ordinal]
        val down = keyDown[StoreKey.DOWN.ordinal]
        val walk = if (up == down) (if (up) walkDir else 0) else if (up) 1 else -1
        if (walk != walkDir) {
            walkDir = walk
            walkHeldFor = 0f
            if (walk != 0) stepLeft = 0f
        }
        val left = keyDown[StoreKey.LEFT.ordinal]
        val right = keyDown[StoreKey.RIGHT.ordinal]
        val turn = if (left == right) (if (left) turnDir else 0) else if (left) 1 else -1
        if (turn != turnDir) {
            if (turn == 0 && turnLeft == 0f) settleAfterTurn = true
            turnDir = turn
            turnHeldFor = 0f
            if (turn != 0) turnLeft = 0f
        }
    }

    private fun stopWalking() {
        walkDir = 0
        turnDir = 0
        speed = 0f
        turnSpeed = 0f
        stepLeft = 0f
        turnLeft = 0f
        settleAfterTurn = false
        blockedFor = 0f
        bumpSent = false
        sidestepDir = 0
    }

    private fun tickWalk() {
        tickTurn()
        tickStep()
    }

    private fun tickTurn() {
        val target: Float
        if (turnDir != 0) {
            turnHeldFor += TICK
            target = turnDir * ramp(turnHeldFor, TURN_SLOW, TURN_FAST) * comfort.turnScale
        } else if (turnLeft > 0f) {
            target = turnLeftDir * (turnLeft * FINISH_GAIN).coerceIn(TURN_MIN, TURN_SLOW)
        } else {
            target = 0f
        }
        turnSpeed += (target - turnSpeed) * (if (target == 0f) EASE_STOP else EASE_START)
        var d = turnSpeed * TICK
        if (turnLeft > 0f && d * turnLeftDir > 0f) {
            val moved = abs(d)
            if (turnDir == 0 && moved >= turnLeft) {
                d = turnLeft * turnLeftDir
                turnLeft = 0f
                turnSpeed = 0f
            } else {
                turnLeft = max(0f, turnLeft - moved)
            }
        }
        if (target == 0f && abs(turnSpeed) < 0.01f) {
            turnSpeed = 0f
            // A held turn that ends near square with the aisles ends square.
            if (settleAfterTurn) {
                settleAfterTurn = false
                val err = StoreWalkMath.wrappedYaw(nearestCardinal(walker.yaw) - walker.yaw)
                if (abs(err) < SETTLE && abs(err) > 1e-4f) {
                    turnLeft = abs(err)
                    turnLeftDir = if (err > 0f) 1 else -1
                }
            }
        }
        if (d != 0f) {
            walker.yaw = StoreWalkMath.wrappedYaw(walker.yaw + d)
            highlightStale = true
        }
    }

    private fun tickStep() {
        val target: Float
        if (walkDir != 0) {
            walkHeldFor += TICK
            target = walkDir * ramp(walkHeldFor, WALK_SLOW, WALK_FAST) * comfort.walkScale
        } else if (stepLeft > 0f) {
            target = stepDir * (stepLeft * FINISH_GAIN).coerceIn(WALK_MIN, WALK_SLOW)
        } else {
            target = 0f
        }
        speed += (target - speed) * (if (target == 0f) EASE_STOP else EASE_START)
        if (target == 0f && abs(speed) < 0.005f) speed = 0f
        var d = speed * TICK
        if (stepLeft > 0f && d * stepDir > 0f) {
            val moved = abs(d)
            if (walkDir == 0 && moved >= stepLeft) {
                d = stepLeft * stepDir
                stepLeft = 0f
                speed = 0f
            } else {
                stepLeft = max(0f, stepLeft - moved)
            }
        }
        if (d == 0f) {
            blockedFor = 0f
            sidestepDir = 0
            return
        }
        straighten(d)
        advance(d)
        highlightStale = true
    }

    /** Walking down an aisle pulls the heading square with it. */
    private fun straighten(d: Float) {
        if (turnDir != 0 || turnLeft > 0f || abs(speed) < 0.4f) return
        val cardinal = nearestCardinal(walker.yaw)
        val err = StoreWalkMath.wrappedYaw(cardinal - walker.yaw)
        if (err == 0f || abs(err) > STRAIGHTEN_WITHIN) return
        if (!isInAisle(abs(sin(cardinal)) > 0.5f)) return
        val pull = err * min(1f, abs(d) * STRAIGHTEN_PER_METRE)
        val limit = STRAIGHTEN_RATE * TICK
        walker.yaw =
            if (abs(err) < 1e-3f) cardinal
            else StoreWalkMath.wrappedYaw(walker.yaw + pull.coerceIn(-limit, limit))
    }

    /** Something solid close on both sides of a heading along X (or Z). */
    private fun isInAisle(alongX: Boolean): Boolean {
        var low = if (alongX) walker.z - world.roomMinZ else walker.x - world.roomMinX
        var high = if (alongX) world.roomMaxZ - walker.z else world.roomMaxX - walker.x
        for (i in 0 until world.solidCount) {
            val min: Float
            val max: Float
            val at: Float
            if (alongX) {
                if (walker.x < world.solidMinX(i) - AISLE_SLOP || walker.x > world.solidMaxX(i) + AISLE_SLOP) continue
                min = world.solidMinZ(i)
                max = world.solidMaxZ(i)
                at = walker.z
            } else {
                if (walker.z < world.solidMinZ(i) - AISLE_SLOP || walker.z > world.solidMaxZ(i) + AISLE_SLOP) continue
                min = world.solidMinX(i)
                max = world.solidMaxX(i)
                at = walker.x
            }
            if (max <= at) low = min(low, at - max) else if (min >= at) high = min(high, min - at)
        }
        return low + high <= AISLE_WIDTH
    }

    private fun advance(d: Float) {
        val sign = if (d > 0f) 1f else -1f
        val fx = walker.forwardX * sign
        val fz = walker.forwardZ * sign
        val length = abs(d)
        var dx = fx * length
        var dz = fz * length
        if (sidestepDir != 0) {
            val side = min(SIDESTEP_SPEED * TICK, sidestepLeft)
            dx += -fz * sidestepDir * side
            dz += fx * sidestepDir * side
            sidestepLeft -= side
            if (sidestepLeft <= 0f) sidestepDir = 0
        }
        val x0 = walker.x
        val z0 = walker.z
        StoreWalkMath.slide(walker, dx, dz, world, RADIUS)
        val progress = (walker.x - x0) * fx + (walker.z - z0) * fz
        if (progress < BLOCKED_BELOW * length) {
            blockedFor += TICK
            if (blockedFor > BLOCKED_SECONDS && sidestepDir == 0) startSidestep(fx, fz)
        } else {
            blockedFor = 0f
            bumpSent = false
        }
    }

    /**
     * Blocked head-on. If moving a little to one side clears the way ahead,
     * do that; a shelf with boxes in front is only left when its end is close,
     * because there the visitor means to stand.
     */
    private fun startSidestep(fx: Float, fz: Float) {
        val reach = if (highlighted >= 0) SIDESTEP_NEAR else SIDESTEP_FAR
        var n = 1
        while (n * SIDESTEP_PROBE <= reach) {
            val offset = n * SIDESTEP_PROBE
            for (side in -1..1 step 2) {
                val px = walker.x - fz * side * offset
                val pz = walker.z + fx * side * offset
                // Probed a hair narrower than the body, which is touching.
                if (world.isSegmentClear(walker.x, walker.z, px, pz, RADIUS - 0.02f) &&
                    world.isSegmentClear(px, pz, px + fx * SIDESTEP_AHEAD, pz + fz * SIDESTEP_AHEAD, RADIUS - 0.02f)
                ) {
                    sidestepDir = side
                    sidestepLeft = offset + 0.02f
                    return
                }
            }
            n++
        }
        if (!bumpSent) {
            bumpSent = true
            emit(StoreEvent.Bumped)
        }
    }

    private fun refreshHighlight() {
        highlightStale = false
        val found = StorePicking.focus(world, walker.x, walker.z, walker.yaw, highlighted, BROWSE_DISTANCE)
        if (found == highlighted) return
        highlighted = found
        emit(StoreEvent.HighlightChanged(idOf(found)))
    }

    // BROWSE

    private fun enterBrowse(slot: Int) {
        rebase(GLIDE_MODE) {
            // Keep walking momentum in the glide instead of stopping dead.
            val vx = walker.forwardX * speed
            val vz = walker.forwardZ * speed
            val turning = turnSpeed
            stopWalking()
            releaseAll()
            select(slot)
            standAtSelection()
            mode = StoreMode.BROWSE
            if (!comfort.reduceMotion) {
                springs[0].velocity += vx
                springs[2].velocity += vz
                springs[3].velocity += turning
            }
        }
        emit(StoreEvent.ModeChanged(StoreMode.WALK, StoreMode.BROWSE))
        idOf(slot)?.let { emit(StoreEvent.SelectionChanged(it)) }
    }

    private fun select(slot: Int) {
        selected = slot
        rowY = world.slotY(slot)
        column = shelves.along(slot)
    }

    /** The feet go where the browse camera is, so leaving BROWSE is already there. */
    private fun standAtSelection() {
        walker.x = world.slotX(selected) + world.facingX(selected) * BROWSE_DISTANCE
        walker.z = world.slotZ(selected) + world.facingZ(selected) * BROWSE_DISTANCE
        walker.yaw = ShelfMap.yawToward(-world.facingX(selected), -world.facingZ(selected))
        walker.vx = 0f
        walker.vz = 0f
        highlighted = selected
        // True in BROWSE; once walking, a level gaze may see another row.
        highlightStale = true
    }

    private fun moveSelection(key: StoreKey, repeated: Boolean) {
        val next = shelves.neighbor(selected, key, rowY, column)
        if (next < 0) {
            if (!repeated) emit(StoreEvent.ShelfEdge(key))
            return
        }
        rebase(GLIDE_STEP) {
            if (key == StoreKey.LEFT || key == StoreKey.RIGHT) column = shelves.along(next) else rowY = world.slotY(next)
            selected = next
            standAtSelection()
        }
        idOf(next)?.let { emit(StoreEvent.SelectionChanged(it)) }
    }

    private fun leaveBrowse() {
        rebase(GLIDE_MODE) { mode = StoreMode.WALK }
        selected = -1
        // A direction still held is not a walk: press it again.
        releaseAll()
        emit(StoreEvent.ModeChanged(StoreMode.BROWSE, StoreMode.WALK))
    }

    // INSPECT

    private fun pickUp() {
        dropHeldBox()
        heldSlot = selected
        springs[HELD].snap(if (comfort.reduceMotion) 1f else 0f)
        springs[HELD].target = 1f
        springs[TURN].snap(0f)
        showingBack = false
        action = StoreAction.PLAY
        releaseAll()
        rebase(GLIDE_MODE) { mode = StoreMode.INSPECT }
        emit(StoreEvent.ModeChanged(StoreMode.BROWSE, StoreMode.INSPECT))
        idOf(selected)?.let { emit(StoreEvent.PickedUp(it)) }
    }

    /** Back with the box already in hand: nothing is played again on the way. */
    private fun holdAtOnce(slot: Int, parked: StoreParked) {
        heldSlot = slot
        springs[HELD].snap(1f)
        showingBack = parked.showingBack
        springs[TURN].snap(if (showingBack) HALF_TURN else 0f)
        action = parked.action
        mode = StoreMode.INSPECT
    }

    private fun pressInspect(key: StoreKey) {
        when (key) {
            StoreKey.LEFT, StoreKey.RIGHT -> {
                springs[TURN].target += if (key == StoreKey.RIGHT) HALF_TURN else -HALF_TURN
                if (comfort.reduceMotion) springs[TURN].snap(springs[TURN].target)
                showingBack = !showingBack
                // Keep the angle small; whole turns look the same.
                val whole = round(springs[TURN].target / FULL_TURN) * FULL_TURN
                if (whole != 0f) {
                    springs[TURN].target -= whole
                    springs[TURN].value -= whole
                }
                emit(StoreEvent.TurnedOver(showingBack))
            }
            StoreKey.UP, StoreKey.DOWN -> {
                val next = if (key == StoreKey.UP) StoreAction.PLAY else StoreAction.DETAILS
                if (next != action) {
                    action = next
                    emit(StoreEvent.ActionChanged(next))
                }
            }
        }
    }

    private fun putBack() {
        springs[HELD].target = 0f
        // Cover outward again on the way to the shelf.
        springs[TURN].target = 0f
        if (comfort.reduceMotion) dropHeldBox()
        showingBack = false
        releaseAll()
        rebase(GLIDE_MODE) { mode = StoreMode.BROWSE }
        emit(StoreEvent.ModeChanged(StoreMode.INSPECT, StoreMode.BROWSE))
        idOf(selected)?.let { emit(StoreEvent.PutBack(it)) }
    }

    private fun dropHeldBox() {
        heldSlot = -1
        springs[HELD].snap(0f)
        springs[TURN].snap(0f)
        showingBack = false
        // Written now, so interpolation cannot show the next box part-way out.
        current[P_HELD] = 0f
        current[P_TURN] = 0f
        previous[P_HELD] = 0f
        previous[P_TURN] = 0f
    }

    // DIRECTORY

    private fun moveDirectory(key: StoreKey) {
        val step = when (key) {
            StoreKey.UP -> -1
            StoreKey.DOWN -> 1
            else -> return
        }
        selectDirectory((directoryIndex + step).coerceIn(0, store.directory.size - 1))
    }

    /** Opens on the section the visitor is standing in front of, or nearest to. */
    private fun nearestDirectoryIndex(): Int {
        val slot = if (selected >= 0) selected else highlighted
        if (slot >= 0) {
            val at = store.directory.indexOfFirst { slot in it.slots }
            if (at >= 0) return at
        }
        return store.directory.indices.minByOrNull {
            ShelfMap.flat(store.directory[it].x - walker.x, store.directory[it].z - walker.z)
        } ?: 0
    }

    // TRAVEL

    private fun tickTravel() {
        if (travelFading) return // tickFade moves the visitor at the black frame
        travelTime += TICK
        if (travelTime > TRAVEL_LIMIT) {
            hurryTravel()
            return
        }
        val stop = travelSection ?: return
        // Look a little ahead on the path, and at the shelf on arrival.
        val remaining = pathLength - pathAt
        val aim = if (remaining < TURN_IN) {
            stop.yaw
        } else {
            val ahead = min(pathLength, pathAt + LOOK_AHEAD)
            val lx = pathX(ahead) - walker.x
            val lz = pathZ(ahead) - walker.z
            if (ShelfMap.flat(lx, lz) < 0.05f) stop.yaw else ShelfMap.yawToward(lx, lz)
        }
        val err = StoreWalkMath.wrappedYaw(aim - walker.yaw)
        val wanted = (err * TRAVEL_TURN_GAIN).coerceIn(-TRAVEL_TURN_RATE, TRAVEL_TURN_RATE)
        turnSpeed += (wanted - turnSpeed) * EASE_TRAVEL
        walker.yaw = StoreWalkMath.wrappedYaw(walker.yaw + turnSpeed * TICK)

        // Turn first, walk after: nobody is carried backwards.
        val facing = if (remaining < TURN_IN) 1f else ((cos(err) - 0.3f) / 0.7f).coerceIn(0f, 1f)
        val cruise = TRAVEL_SPEED * comfort.walkScale * facing
        val limit = min(cruise, sqrt(2f * TRAVEL_ACCEL * max(0f, remaining)) + 0.05f)
        pathSpeed = min(limit, pathSpeed + TRAVEL_ACCEL * TICK)
        pathAt = min(pathLength, pathAt + pathSpeed * TICK)
        // Averaged over a short stretch, which rounds the corners.
        val w = min(ROUNDING, min(pathAt, pathLength - pathAt))
        walker.x = (pathX(pathAt - w) + pathX(pathAt) + pathX(pathAt + w)) / 3f
        walker.z = (pathZ(pathAt - w) + pathZ(pathAt) + pathZ(pathAt + w)) / 3f
        if (pathAt >= pathLength && abs(StoreWalkMath.wrappedYaw(stop.yaw - walker.yaw)) < 0.02f) {
            rebase(GLIDE_MODE) { arrive(stop) }
        }
    }

    /** OK during a walk: fade the rest. */
    private fun hurryTravel() {
        travelFading = true
        fadeIn = false
    }

    private fun arrive(stop: SectionStop) {
        walker.x = stop.x
        walker.z = stop.z
        walker.yaw = stop.yaw
        turnSpeed = 0f
        travelSection = null
        travelFading = false
        mode = StoreMode.WALK
        releaseAll()
        highlighted = stop.slot
        emit(StoreEvent.ModeChanged(StoreMode.TRAVEL, StoreMode.WALK))
        emit(StoreEvent.HighlightChanged(idOf(stop.slot)))
        emit(StoreEvent.Arrived(stop.section))
    }

    private fun cancelTravel() {
        rebase(GLIDE_MODE) {
            travelSection = null
            travelFading = false
            fadeIn = true
            if (!comfort.reduceMotion) springs[YAW].velocity += turnSpeed
            turnSpeed = 0f
            // Cutting a corner can leave the body a hand's width too close.
            StoreWalkMath.slide(walker, 0f, 0f, world, RADIUS)
            mode = StoreMode.WALK
        }
        // The key that cancelled is not a step.
        releaseAll()
        highlighted = -1
        refreshHighlight()
        emit(StoreEvent.ModeChanged(StoreMode.TRAVEL, StoreMode.WALK))
        emit(StoreEvent.TravelCancelled)
    }

    private fun tickFade() {
        if (fadeIn) {
            if (fade > 0f) fade = max(0f, fade - TICK / FADE_SECONDS)
            return
        }
        fade = min(1f, fade + TICK / FADE_SECONDS)
        if (fade >= 1f) {
            fadeIn = true
            val stop = travelSection ?: return
            arrive(stop)
            for (i in 0 until OFFSETS) springs[i].snap(0f)
            writePose(current)
            current.copyInto(previous)
        }
    }

    private fun pathLength(p: FloatArray): Float {
        var total = 0f
        var i = 2
        while (i < p.size) {
            total += ShelfMap.flat(p[i] - p[i - 2], p[i + 1] - p[i - 1])
            i += 2
        }
        return total
    }

    private fun pathX(s: Float): Float = pathCoordinate(s, 0)
    private fun pathZ(s: Float): Float = pathCoordinate(s, 1)

    private fun pathCoordinate(s: Float, axis: Int): Float {
        var left = s.coerceIn(0f, pathLength)
        var i = 2
        while (i < path.size) {
            val length = ShelfMap.flat(path[i] - path[i - 2], path[i + 1] - path[i - 1])
            if (left <= length && length > 0f) {
                return path[i - 2 + axis] + (path[i + axis] - path[i - 2 + axis]) * (left / length)
            }
            left -= length
            i += 2
        }
        return path[path.size - 2 + axis]
    }

    // Parking

    /**
     * Stops the visitor, lets go of every key and returns the exact state.
     * Travel ends where it is. [restore] on a controller for the same store
     * gives the same camera, and the same future for the same keys.
     */
    fun park(): StoreParked {
        if (mode == StoreMode.TRAVEL) cancelTravel()
        stopWalking()
        releaseAll()
        return StoreParked(
            contentHash = store.blueprint.contentHash.toLong(),
            layoutKey = world.layoutKey.toLong(),
            mode = mode,
            returnMode = returnMode,
            x = walker.x,
            z = walker.z,
            yaw = walker.yaw,
            selectedId = idOf(selected),
            highlightedId = idOf(highlighted),
            heldId = idOf(heldSlot),
            rowY = rowY,
            column = column,
            action = action,
            showingBack = showingBack,
            directoryIndex = directoryIndex,
            fade = fade,
            fadingIn = fadeIn,
            glide = glide,
            springs = springs.flatMap { listOf(it.value, it.velocity, it.target) },
            previous = previous.toList(),
            clock = clock,
            ticks = ticks,
        )
    }

    /**
     * Puts back a parked visit. When the store has changed (a title added, a
     * kid's limit lowered), the visitor stands at the same title if it is
     * still here, else at the same spot if that is still floor, else at the
     * door: never at a title this store does not stock. [movedTo] first, where
     * the old store is still known, keeps the place better.
     */
    fun restore(parked: StoreParked) {
        events.clear()
        dropHeldBox()
        stopWalking()
        releaseAll()
        travelSection = null
        travelFading = false
        val slot = parked.selectedId?.let { world.slotIndex(it) } ?: -1
        val same = parked.contentHash == store.blueprint.contentHash.toLong() &&
            parked.layoutKey == world.layoutKey.toLong() &&
            parked.springs.size == SPRINGS * 3 && parked.previous.size == POSE &&
            parked.x.isFinite() && parked.z.isFinite() && parked.yaw.isFinite() &&
            (parked.springs + parked.previous).all { it.isFinite() } && parked.clock in -CLOCK_SLACK..1.0
        val needsSlot = { m: StoreMode -> m == StoreMode.BROWSE || m == StoreMode.INSPECT }
        val wanted = if (parked.mode == StoreMode.TRAVEL) StoreMode.WALK else parked.mode
        val under = if (wanted == StoreMode.DIRECTORY) parked.returnMode else wanted
        if (same && (slot >= 0 || !needsSlot(under))) {
            mode = wanted
            returnMode = if (needsSlot(parked.returnMode)) StoreMode.BROWSE else StoreMode.WALK
            walker.x = parked.x
            walker.z = parked.z
            walker.yaw = parked.yaw
            selected = slot
            highlighted = parked.highlightedId?.let { world.slotIndex(it) } ?: -1
            heldSlot = parked.heldId?.let { world.slotIndex(it) } ?: -1
            rowY = parked.rowY
            column = parked.column
            action = parked.action
            showingBack = parked.showingBack
            directoryIndex = parked.directoryIndex.coerceIn(0, max(0, store.directory.size - 1))
            fade = parked.fade
            fadeIn = parked.fadingIn
            glide = if (parked.glide == GLIDE_STEP) GLIDE_STEP else GLIDE_MODE
            highlightStale = true
            for (i in 0 until SPRINGS) {
                springs[i].value = parked.springs[i * 3]
                springs[i].velocity = parked.springs[i * 3 + 1]
                springs[i].target = parked.springs[i * 3 + 2]
            }
            clock = parked.clock
            ticks = parked.ticks
            writePose(current)
            parked.previous.forEachIndexed { i, v -> previous[i] = v }
        } else {
            for (s in springs) s.snap(0f)
            fade = 0f
            fadeIn = true
            clock = 0.0
            ticks = 0
            if (slot >= 0 && needsSlot(under)) {
                select(slot)
                standAtSelection()
                mode = StoreMode.BROWSE
                if (parked.moved && wanted == StoreMode.INSPECT && parked.heldId == parked.selectedId) holdAtOnce(slot, parked)
            } else {
                selected = -1
                highlighted = -1
                mode = StoreMode.WALK
                val fits = parked.x.isFinite() && parked.z.isFinite() && parked.yaw.isFinite() &&
                    world.isClear(parked.x, parked.z, RADIUS)
                walker.x = if (fits) parked.x else store.blueprint.layout.spawnPosition.x
                walker.z = if (fits) parked.z else store.blueprint.layout.spawnPosition.z
                walker.yaw = if (fits) StoreWalkMath.wrappedYaw(parked.yaw) else store.blueprint.layout.spawnYaw
                refreshHighlight()
                events.clear()
            }
            writePose(current)
            current.copyInto(previous)
        }
        publish()
    }

    // Poses

    /** The mode whose camera and focus apply: an open directory keeps the one under it. */
    private val effectiveMode: StoreMode get() = if (mode == StoreMode.DIRECTORY) returnMode else mode

    private fun changeMode(to: StoreMode) {
        val from = mode
        if (from == to) return
        mode = to
        releaseAll()
        emit(StoreEvent.ModeChanged(from, to))
    }

    private val baseBefore = FloatArray(OFFSETS)
    private val baseAfter = FloatArray(OFFSETS)

    /** Runs a jump of the pose underneath and turns it into an easing offset. */
    private inline fun rebase(omega: Float, change: () -> Unit) {
        writeBase(baseBefore)
        change()
        writeBase(baseAfter)
        glide = omega
        for (i in 0 until OFFSETS) {
            if (comfort.reduceMotion) {
                springs[i].snap(0f)
            } else {
                val jump = baseBefore[i] - baseAfter[i]
                springs[i].value += if (i == YAW) StoreWalkMath.wrappedYaw(jump) else jump
            }
        }
        springs[YAW].value = StoreWalkMath.wrappedYaw(springs[YAW].value)
        if (comfort.reduceMotion) {
            writePose(current)
            current.copyInto(previous)
        }
    }

    /** The pose the mode asks for: x, y, z, yaw, pitch, fov. */
    private fun writeBase(out: FloatArray) {
        val eye = StoreWalkParams.EYE_HEIGHT
        val m = effectiveMode
        if ((m == StoreMode.BROWSE || m == StoreMode.INSPECT) && selected >= 0) {
            // Bend toward low shelves rather than stare down at them.
            val y = eye + (world.slotY(selected) - eye) * BROWSE_BEND
            out[0] = world.slotX(selected) + world.facingX(selected) * BROWSE_DISTANCE
            out[1] = y
            out[2] = world.slotZ(selected) + world.facingZ(selected) * BROWSE_DISTANCE
            out[YAW] = ShelfMap.yawToward(-world.facingX(selected), -world.facingZ(selected))
            out[PITCH] = ShelfMap.pitchToward(world.slotY(selected) - y, BROWSE_DISTANCE)
            out[FOV] = if (m == StoreMode.INSPECT) FOV_INSPECT else FOV_BROWSE
        } else {
            out[0] = walker.x
            out[1] = eye
            out[2] = walker.z
            out[YAW] = walker.yaw
            out[PITCH] = 0f
            out[FOV] = FOV_WALK
        }
    }

    private fun writePose(out: FloatArray) {
        writeBase(out)
        for (i in 0 until OFFSETS) out[i] += springs[i].value
        out[YAW] = StoreWalkMath.wrappedYaw(out[YAW])
        out[P_HELD] = springs[HELD].value
        out[P_TURN] = springs[TURN].value
    }

    private fun sameAsPrevious(): Boolean {
        for (i in 0 until POSE) if (current[i] != previous[i]) return false
        return true
    }

    private fun publish() {
        val a = (clock / TICK_D).toFloat().coerceIn(0f, 1f)
        camera.x = lerp(previous[0], current[0], a)
        camera.y = lerp(previous[1], current[1], a)
        camera.z = lerp(previous[2], current[2], a)
        camera.yaw = StoreWalkMath.wrappedYaw(
            previous[YAW] + StoreWalkMath.wrappedYaw(current[YAW] - previous[YAW]) * a,
        )
        camera.pitch = lerp(previous[PITCH], current[PITCH], a)
        camera.fov = lerp(previous[FOV], current[FOV], a)
        publishHeld(lerp(previous[P_HELD], current[P_HELD], a), lerp(previous[P_TURN], current[P_TURN], a))
    }

    /** Between its shelf and a spot fixed in front of this frame's camera. */
    private fun publishHeld(progress: Float, turn: Float) {
        held.slot = heldSlot
        held.progress = progress
        if (heldSlot < 0) return
        val cosP = cos(camera.pitch)
        val sinP = sin(camera.pitch)
        val sinY = sin(camera.yaw)
        val cosY = cos(camera.yaw)
        val hx = camera.x - sinY * cosP * HAND_DISTANCE + cosY * comfort.inspectOffsetX
        val hy = camera.y + sinP * HAND_DISTANCE
        val hz = camera.z - cosY * cosP * HAND_DISTANCE - sinY * comfort.inspectOffsetX
        val shelfYaw = ShelfMap.yawToward(-world.facingX(heldSlot), -world.facingZ(heldSlot))
        held.x = lerp(world.slotX(heldSlot), hx, progress)
        held.y = lerp(world.slotY(heldSlot), hy, progress)
        held.z = lerp(world.slotZ(heldSlot), hz, progress)
        held.yaw = StoreWalkMath.wrappedYaw(
            shelfYaw + StoreWalkMath.wrappedYaw(camera.yaw - shelfYaw) * progress,
        )
        held.pitch = camera.pitch * progress
        held.turn = turn
    }

    // Small things

    private fun startRepeat(key: StoreKey) {
        repeatKey = key
        repeatIn = REPEAT_FIRST
        repeatCount = 0
    }

    private fun tickRepeat() {
        val key = repeatKey ?: return
        if (mode != StoreMode.BROWSE && mode != StoreMode.DIRECTORY) return
        repeatIn -= TICK
        if (repeatIn > 0f) return
        repeatCount++
        repeatIn += max(REPEAT_FAST, REPEAT_SLOW - repeatCount * REPEAT_GAIN)
        if (mode == StoreMode.BROWSE) moveSelection(key, repeated = true) else moveDirectory(key)
    }

    private fun emit(event: StoreEvent) {
        // Nobody reading: keep the newest, so a forgotten queue cannot grow.
        if (events.size >= MAX_EVENTS) events.removeFirst()
        events.addLast(event)
    }

    private fun idOf(slot: Int): String? =
        if (slot < 0) null else store.blueprint.layout.slots[slot].itemId

    private fun anyKeyDown(): Boolean {
        for (b in keyDown) if (b) return true
        return false
    }

    private fun allAtRest(): Boolean {
        for (s in springs) if (!s.atRest) return false
        return true
    }

    /** Angle to the next 15° mark that way, at least a third of a step on. */
    private fun toNextMark(dir: Int): Float {
        val at = walker.yaw / TURN_STEP * dir
        var next = floor(at) + 1f
        if (next - at < 1f / 3f) next += 1f
        return (next - at) * TURN_STEP
    }

    companion object {
        /** One simulation tick (s). */
        const val TICK = 1f / 120f
        private const val TICK_D = 1.0 / 120.0
        private const val CLOCK_SLACK = 1e-6

        /** The most time one [update] advances: a longer gap was not walked through. */
        const val MAX_FRAME = 0.25f

        /** A tapped step (m) and a tapped turn (rad, 15°). */
        const val STEP = 0.4f
        const val TURN_STEP = (PI / 12).toFloat()

        /** The walker keeps further from shelves than the bare collision body. */
        const val RADIUS = 0.5f

        /** The browse camera's distance from a box. */
        const val BROWSE_DISTANCE = 0.95f
        const val FOV_WALK = 60f
        const val FOV_BROWSE = 48f
        const val FOV_INSPECT = 44f

        private const val WALK_SLOW = 1.2f
        private const val WALK_FAST = StoreWalkParams.MAX_SPEED
        private const val WALK_MIN = 0.08f
        private const val TURN_SLOW = 1.0f
        private const val TURN_FAST = StoreWalkParams.MAX_YAW_RATE
        private const val TURN_MIN = 0.06f
        private const val RAMP_AFTER = 0.2f
        private const val RAMP_OVER = 1.1f
        private const val FINISH_GAIN = 10f
        private val EASE_START = 1f - exp(-TICK / StoreWalkParams.VELOCITY_SMOOTHING)
        private val EASE_STOP = 1f - exp(-TICK / StoreWalkParams.STOP_SMOOTHING)

        private val SETTLE = (8 * PI / 180).toFloat()
        private val STRAIGHTEN_WITHIN = (35 * PI / 180).toFloat()
        private const val STRAIGHTEN_PER_METRE = 1.6f
        private const val STRAIGHTEN_RATE = 0.9f
        private const val AISLE_WIDTH = 2.6f
        private const val AISLE_SLOP = 0.2f

        private const val BLOCKED_BELOW = 0.35f
        private const val BLOCKED_SECONDS = 0.12f
        private const val SIDESTEP_SPEED = 0.9f
        private const val SIDESTEP_PROBE = 0.1f
        private const val SIDESTEP_NEAR = 0.3f
        private const val SIDESTEP_FAR = 1.1f
        private const val SIDESTEP_AHEAD = 0.5f

        /** The highlight is picked every fourth tick: 30 times a second. */
        private const val FOCUS_EVERY = 4

        private const val BROWSE_BEND = 0.75f
        private const val HAND_DISTANCE = 0.62f
        private const val HALF_TURN = PI.toFloat()
        private const val FULL_TURN = (2 * PI).toFloat()

        private const val GLIDE_STEP = 11f
        private const val GLIDE_MODE = 7f
        private const val HAND_OMEGA = 9f
        private const val TURN_OMEGA = 9f
        private val DECAY_STEP = Spring.decay(GLIDE_STEP, TICK)
        private val DECAY_MODE = Spring.decay(GLIDE_MODE, TICK)
        private val DECAY_HAND = Spring.decay(HAND_OMEGA, TICK)
        private val DECAY_TURN = Spring.decay(TURN_OMEGA, TICK)

        private const val REPEAT_FIRST = 0.38f
        private const val REPEAT_SLOW = 0.17f
        private const val REPEAT_FAST = 0.085f
        private const val REPEAT_GAIN = 0.012f

        private const val WALKED_LIMIT = 16f
        private const val TRAVEL_SPEED = 3.0f
        private const val TRAVEL_ACCEL = 3.5f
        private const val TRAVEL_TURN_RATE = 2.4f
        private const val TRAVEL_TURN_GAIN = 5f
        private const val TRAVEL_LIMIT = 14f
        private val EASE_TRAVEL = 1f - exp(-TICK / 0.12f)
        private const val LOOK_AHEAD = 1.2f
        private const val TURN_IN = 0.9f
        private const val ROUNDING = 0.2f
        private const val FADE_SECONDS = 0.25f

        private const val MAX_EVENTS = 256

        private const val YAW = 3
        private const val PITCH = 4
        private const val FOV = 5
        private const val OFFSETS = 6
        private const val HELD = 6
        private const val TURN = 7
        private const val SPRINGS = 8
        private const val P_HELD = 6
        private const val P_TURN = 7
        private const val POSE = 8

        private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

        private fun ramp(heldFor: Float, slow: Float, fast: Float): Float {
            val t = ((heldFor - RAMP_AFTER) / RAMP_OVER).coerceIn(0f, 1f)
            return slow + (fast - slow) * t * t * (3 - 2 * t)
        }

        private const val QUARTER = (PI / 2).toFloat()

        private fun nearestCardinal(yaw: Float): Float =
            StoreWalkMath.wrappedYaw(round(yaw / QUARTER) * QUARTER)
    }
}
