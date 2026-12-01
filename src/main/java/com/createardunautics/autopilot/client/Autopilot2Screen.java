package com.createardunautics.autopilot.client;

import com.createardunautics.autopilot.Autopilot2BlockEntity;
import com.createardunautics.autopilot.Autopilot2Networking;
import com.createardunautics.autopilot.ControlChannel;
import com.createardunautics.autopilot.TerminalKeys;
import com.createardunautics.autopilot.flight.ApMode;
import com.createardunautics.autopilot.flight.FlightInput;
import com.createardunautics.core.Lang;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.Mth;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

/**
 * Mission Crafter UI
 */
public class Autopilot2Screen extends CanvasScreen {

    private static final int LABEL = 0xFFCCCCCC;

    private static final int TAB_DATA = 0;
    private static final int TAB_PLAN = 1;
    private static final int TAB_PARAMS = 2;
    private static final int TAB_IO = 3;

    private static final int HEADER_H = 20;
    private static final int NAV_W = 46;
    private static final int NAV_H = 30;
    private static final int NAV_GAP = 2;

    private static final int PANEL_MODES = 0;
    private static final int PANEL_LOG = 1;
    private static final int DATA_COLUMN_MIN = 150;
    private static final int PANEL_TAB_H = 13;
    private static final int STRIP_H = 14;
    private static final int TARGET_BUTTON = 11;
    private static final int BOX_BUTTON_H = 16;
    private static final int PLAN_SIDE_W = 252;
    private static final int FIELD_H = 14;
    private static final int TABLE_ROW_H = 16;
    private static final int COMMAND_W = 56;
    private static final int MAX_ROWS = 64;
    private static final int BOX_FIELD_W = 56;
    private static final int FLY_MARK = 0xFF55FF55;
    // the plane's red and the dash and gap of its line in canvas units
    private static final int PATH_MARK = 0xFFE23A30;
    private static final int PATH_DASH = 6;
    private static final int PATH_DASH_ON = 4;
    private static final int PATH_SEARCH = 12;
    private static final int ROUTE_SAVE_TICKS = 20;
    private static final String ROUTE_HEADER = "MissionCrafter route";
    private static final int PARAM_STRIP_H = BOX_BUTTON_H + 5;
    private static final int PARAM_CTRL_W = 130;
    private static final int PARAM_SECTION = 2;
    private static final int TREE_BOX = 9;
    private static final int TREE_NAME_X = 17;
    private static final int TREE_LINE = 0xFF6A6C6E;
    private static final int TREE_DEAD = 0xFF777777;
    private static final int IO_WIDE = 76;
    private static final int IO_NARROW = 56;

    private static final double MAP_MIN_SCALE = 0.02;
    private static final double MAP_MAX_SCALE = 8.0;

    private final BlockPos pos;

    // server state
    private final List<FlightInput.Waypoint> waypoints = new ArrayList<>();
    private double[] gains = new double[Autopilot2Networking.GAINS_LEN];
    private List<Autopilot2Networking.IoRow> ioRows = List.of();
    private List<Autopilot2Networking.ServoRow> servoRows = List.of();
    private FlightInput.Runway runwayIn;
    private double maxPitch, maxRoll, maxYaw, cruiseSet;
    private double approachDist, takeoffClimb, dropRadius, groundClearance;
    private boolean oneWay;
    private boolean allowReattack = true;
    private boolean allowGoAround = true;
    private double reattackDist = 60;
    private double attackSpeed;
    private double diveAngleDeg;
    private int endAction = FlightInput.END_CYCLE;
    private double loiterRadius = 120;
    private boolean keepLoaded;
    private int gyroMode;
    private int gyroRollStatic = 15;
    private int gyroPitchStatic = 15;
    private double stabClimbFactor = 1.0;
    private double tuneAlt = 0.0;
    private double fbwaRoll = 45.0, fbwaPitchUp = 20.0, fbwaPitchDown = 25.0;
    private final double[] runwayTyped = new double[5];

    // live status
    private ApMode mode = ApMode.OFF;
    private Component phase = Component.empty();
    private double speed, alt, dist, distRunway = -1;
    private int wpIndex;
    private boolean hasShip, tunedRates, tunedSpeed, needRetune, liftExcess, dropActive;
    private double planeX, planeZ, planeYaw = Double.NaN;
    private double roll = Double.NaN, pitch = Double.NaN;
    private FlightInput.Waypoint guidedTarget;
    private double[] path = new double[0];
    private java.util.List<Component> tuneLog = java.util.List.of();

    // what this frame shows see updateLive()
    private boolean liveReady;
    private double liveRoll, livePitch, liveYaw, liveX, liveZ, liveAlt, liveSpeed;

    private int tab;
    private boolean routeDirty;
    private int routeIdle;
    private boolean paramsDirty;
    private int refreshTimer;

    private Component hint;

    // the frame the open tab lives in
    private int navY;
    private int bodyX0, bodyY0, bodyX1, bodyY1;

    // each map keeps its own view DATA follows the aircraft and PLAN stays where the player left it
    private static final class MapView {
        double camX, camZ;
        double scale = 0.22;
        boolean ready;
    }

    private final MapView dataMap = new MapView();
    private final MapView planMap = new MapView();
    private MapView map = dataMap;
    private boolean dragging;
    private int dragWp = -1;
    // wp reachability recomputed every frame from the tuned performance
    private boolean[] wpBad = new boolean[0];
    private double dragLastX, dragLastY;
    private int mapX0, mapY0, mapX1, mapY1;

    // PLAN widgets
    private EditBox defAltBox, wpRadiusBox;
    private int wpScroll;
    private String pDefAlt = "80", pWpRadius = "12";
    private int sideX, sideRowY, wpListY, tableBottom, tableX1;
    private int colCmdX, colXX, colZX, colAltX, colCoordW, colAltW;
    // Altitude cells becomes OUTPUT rows while focused column is the IO block type
    private final java.util.Set<EditBox> ioFields = new java.util.HashSet<>();
    private final List<Component> commandLabels = labels("gui.ap.plan.cmd.waypoint", "gui.ap.plan.cmd.takeoff",
            "gui.ap.plan.cmd.output");
    private DropMenu dropMenu;
    private int stripTextEnd;

    // DATA tab
    private int dataSplitX, hudY1, panelY0, phaseY, sliderX;
    private int dataPanel = PANEL_MODES;
    private int logScroll;
    private boolean follow = true;
    private MessageBox messageBox;
    private double flyX, flyZ;

    // PARAMS tree with widgets built only for the rows in view
    private final List<ParamRow> paramRows = new ArrayList<>();
    private String openingSection;
    private final java.util.Set<String> openSections = new java.util.HashSet<>();
    private final List<Component> endActionLabels = labels("gui.ap.end.loiter", "gui.ap.end.cycle", "gui.ap.end.rtl");
    private final List<Component> gyroModeLabels = labels("gui.ap.gyro.none", "gui.ap.gyro.static",
            "gui.ap.gyro.dynamic", "gui.ap.gyro.dyn_pitch");
    private int paramScroll;
    private int treeX0, treeY0, treeX1, treeY1, treeCtrlX;
    private int paramStripY;
    private boolean paramsStale;
    private EditBox fileNameBox;
    private String pFileName = "plane1";

    // IO tree
    private final List<ParamRow> ioTree = new ArrayList<>();
    private int ioScroll;
    // options of the axis dropdown and the channel each one stands for
    private final List<Component> axisLabels = List.of(ControlChannel.ROLL.label(), ControlChannel.PITCH.label(),
            ControlChannel.YAW.label());
    private static final List<Integer> AXES = List.of(ControlChannel.ROLL.ordinal(), ControlChannel.PITCH.ordinal(),
            ControlChannel.YAW.ordinal());
    private final List<Component> inputLabels = labels("gui.ap.io.engage", "gui.ap.io.mode");
    private final List<Component> outputLabels = labels("gui.ap.io.drop", "gui.ap.io.gyro", "gui.ap.io.key");
    // options of a Mode input and the mode each one stands for
    private final List<Component> modeLabels = labels("gui.ap.btn.off", "gui.ap.btn.fbwa", "gui.ap.btn.fbwb",
            "gui.ap.auto", "gui.ap.rtl", "gui.ap.btn.loiter", "gui.ap.btn.takeoff");
    private static final List<ApMode> INPUT_MODES = List.of(ApMode.OFF, ApMode.FBWA, ApMode.FBWB, ApMode.AUTO,
            ApMode.LAND, ApMode.LOITER, ApMode.TAKEOFF);
    // IO row waiting for a key or -1
    private int keyTarget = -1;

    private static final class ParamRow {
        final Component label;
        final int kind;                        // 0 for a number PARAM_SECTION for a category else its control
        final String section;
        final java.util.function.Supplier<String> source;   // what the block says for a number
        java.util.function.DoubleConsumer sink;   // where a number goes back NaN when it does not parse
        String value = "";
        final List<AbstractWidget> controls = new ArrayList<>();   // while the row is in view
        java.util.function.IntConsumer place;
        java.util.function.BooleanSupplier dead;

        ParamRow(Component label, int kind, String section, java.util.function.Supplier<String> source) {
            this.label = label;
            this.kind = kind;
            this.section = section;
            this.source = source;
        }
    }

    private static List<Component> labels(String... keys) {
        List<Component> labels = new ArrayList<>(keys.length);
        for (String key : keys) {
            labels.add(Lang.tr(key));
        }
        return labels;
    }

    public Autopilot2Screen(Autopilot2Networking.UiPayload payload) {
        super(Component.translatable("block.createardunautics.autopilot_mk2"));
        this.pos = payload.pos();
        Ap2MapCache.enter(payload.mapWorld());
        acceptStatus(payload);
        acceptRoute(payload);
        acceptParams(payload);
        buildParamRows();
        reloadParamValues();
        List<FlightInput.Waypoint> points = FlightInput.points(waypoints);
        if (!points.isEmpty()) {
            pWpRadius = fmt(points.get(0).radius());
        }
    }

    public BlockPos getPos() {
        return pos;
    }

    public String exportFileName() {
        return fileNameBox != null && !fileNameBox.getValue().isEmpty()
                ? fileNameBox.getValue().replaceAll("[^\\wа-яА-Я-]", "_") : pFileName;
    }

    // state sync

    private void acceptStatus(Autopilot2Networking.UiPayload payload) {
        mode = ApMode.byOrdinal(payload.mode());
        phase = payload.phase();
        speed = payload.speed();
        alt = payload.alt();
        dist = payload.dist();
        distRunway = payload.distRunway();
        wpIndex = payload.wpIndex();
        hasShip = payload.hasShip();
        tunedRates = payload.tunedRates();
        tunedSpeed = payload.tunedSpeed();
        needRetune = payload.needRetune();
        liftExcess = payload.liftExcess();
        dropActive = payload.dropActive();
        planeX = payload.planeX();
        planeZ = payload.planeZ();
        planeYaw = payload.planeYaw();
        roll = payload.roll();
        pitch = payload.pitch();
        guidedTarget = payload.guided();
        path = payload.path();
        tuneLog = payload.tuneLog();
        ioRows = payload.ioRows();
        servoRows = payload.servoRows();
    }

    private void acceptRoute(Autopilot2Networking.UiPayload payload) {
        waypoints.clear();
        waypoints.addAll(payload.waypoints());
    }

    private void acceptParams(Autopilot2Networking.UiPayload payload) {
        runwayIn = payload.runway();
        maxPitch = payload.maxPitch();
        maxRoll = payload.maxRoll();
        maxYaw = payload.maxYaw();
        cruiseSet = payload.cruiseSet();
        approachDist = payload.approachDist();
        takeoffClimb = payload.takeoffClimb();
        dropRadius = payload.dropRadius();
        oneWay = payload.oneWay();
        groundClearance = payload.groundClearance();
        allowReattack = payload.allowReattack();
        allowGoAround = payload.allowGoAround();
        reattackDist = payload.reattackDist();
        attackSpeed = payload.attackSpeed();
        diveAngleDeg = payload.diveAngleDeg();
        endAction = payload.endAction();
        loiterRadius = payload.loiterRadius();
        keepLoaded = payload.keepLoaded();
        gyroMode = payload.gyroMode();
        gyroRollStatic = payload.gyroRollStatic();
        gyroPitchStatic = payload.gyroPitchStatic();
        stabClimbFactor = payload.stabClimbFactor();
        tuneAlt = payload.tuneAlt();
        fbwaRoll = payload.fbwa()[0];
        fbwaPitchUp = payload.fbwa()[1];
        fbwaPitchDown = payload.fbwa()[2];
        gains = payload.gains();
    }


     // what every mode uses first

    private void buildParamRows() {
        section("flight");
        number("cruise", () -> fmt(cruiseSet), v -> cruiseSet = orKeep(v, cruiseSet));
        number("clearance", () -> fmt(groundClearance), v -> groundClearance = orKeep(v, groundClearance));
        toggle("keep_loaded", 5);
        modeSection(ApMode.FBWA);
        number("fbwa_roll", () -> fmt(fbwaRoll), v -> fbwaRoll = orKeep(v, fbwaRoll));
        number("fbwa_pitch_up", () -> fmt(fbwaPitchUp), v -> fbwaPitchUp = orKeep(v, fbwaPitchUp));
        number("fbwa_pitch_down", () -> fmt(fbwaPitchDown), v -> fbwaPitchDown = orKeep(v, fbwaPitchDown));
        modeSection(ApMode.FBWB);
        number("stab_climb", () -> fmt(stabClimbFactor), v -> stabClimbFactor = orKeep(v, stabClimbFactor));
        modeSection(ApMode.AUTO);
        toggle("end_action", 4);
        toggle("one_way", 1);
        number("drop_radius", () -> fmt(dropRadius), v -> dropRadius = orKeep(v, dropRadius));
        toggle("reattack", 3);
        number("reattack_dist", () -> fmt(reattackDist), v -> reattackDist = orKeep(v, reattackDist));
        number("attack_speed", () -> fmt(attackSpeed), v -> attackSpeed = orKeep(v, attackSpeed));
        number("dive_angle", () -> fmt(diveAngleDeg), v -> diveAngleDeg = orKeep(v, diveAngleDeg));
        modeSection(ApMode.LAND);
        number("runway_start_x", () -> runwayIn != null ? fmt(runwayIn.startX()) : "", v -> runwayTyped[0] = v);
        number("runway_start_z", () -> runwayIn != null ? fmt(runwayIn.startZ()) : "", v -> runwayTyped[1] = v);
        number("runway_end_x", () -> runwayIn != null ? fmt(runwayIn.endX()) : "", v -> runwayTyped[2] = v);
        number("runway_end_z", () -> runwayIn != null ? fmt(runwayIn.endZ()) : "", v -> runwayTyped[3] = v);
        number("runway_alt", () -> runwayIn != null ? fmt(runwayIn.alt()) : "", v -> runwayTyped[4] = v);
        number("approach", () -> fmt(approachDist), v -> approachDist = orKeep(v, approachDist));
        toggle("go_around", 7);
        modeSection(ApMode.LOITER);
        number("loiter_radius", () -> fmt(loiterRadius), v -> loiterRadius = orKeep(v, loiterRadius));
        modeSection(ApMode.TAKEOFF);
        number("takeoff_climb", () -> fmt(takeoffClimb), v -> takeoffClimb = orKeep(v, takeoffClimb));
        modeSection(ApMode.AUTOTUNE);
        number("tune_alt", () -> fmt(tuneAlt), v -> tuneAlt = orKeep(v, tuneAlt));
        section("gyro");
        toggle("gyro", 6);
        number("gyro_roll", () -> fmt(gyroRollStatic), v -> gyroRollStatic = (int) orKeep(v, gyroRollStatic));
        number("gyro_pitch", () -> fmt(gyroPitchStatic), v -> gyroPitchStatic = (int) orKeep(v, gyroPitchStatic));
        section("limits");
        number("max_pitch", () -> fmt(maxPitch), v -> maxPitch = orKeep(v, maxPitch));
        number("max_roll", () -> fmt(maxRoll), v -> maxRoll = orKeep(v, maxRoll));
        number("max_yaw", () -> fmt(maxYaw), v -> maxYaw = orKeep(v, maxYaw));
        section("roll_pid");
        gain("roll_ff", 0, true);
        gain("roll_p", 1, true);
        gain("roll_i", 2, true);
        gain("roll_d", 3, true);
        section("pitch_pid");
        gain("pitch_ff", 4, true);
        gain("pitch_p", 5, true);
        gain("pitch_i", 6, true);
        gain("pitch_d", 7, true);
        section("yaw_pid");
        gain("yaw_ff", 8, true);
        gain("yaw_p", 9, true);
        gain("yaw_i", 10, true);
        gain("yaw_d", 11, true);
        section("speeds");
        gain("vmin", 12, false);
        gain("vmax", 13, false);
        gain("cruise_learned", 14, false);
        gain("climb_max", 15, false);
        gain("sink_max", 16, false);
        gain("trim_throttle", 17, true);
        gain("trim_pitch", 18, true);
        section("signs");
        gain("sign_roll", 19, false);
        gain("sign_pitch", 20, false);
        gain("sign_yaw", 21, false);
    }

    private void section(String name) {
        openingSection = name;
        paramRows.add(new ParamRow(Lang.tr("gui.ap.section." + name), PARAM_SECTION, name, null));
    }

    private void modeSection(ApMode mode) {
        openingSection = "mode_" + mode.name().toLowerCase(java.util.Locale.ROOT);
        paramRows.add(new ParamRow(mode.label(), PARAM_SECTION, openingSection, null));
    }

    private void toggle(String name, int kind) {
        paramRows.add(new ParamRow(Lang.tr("gui.ap.param." + name), kind, openingSection, null));
    }

    private void number(String name, java.util.function.Supplier<String> source, java.util.function.DoubleConsumer sink) {
        ParamRow row = new ParamRow(Lang.tr("gui.ap.param." + name), 0, openingSection, source);
        row.sink = sink;
        paramRows.add(row);
    }

    private void gain(String name, int index, boolean fine) {
        number(name, () -> fine ? fmtG(gains[index]) : fmt(gains[index]), v -> gains[index] = orKeep(v, gains[index]));
    }

    private boolean reloadParamValues() {
        boolean moved = false;
        for (ParamRow row : paramRows) {
            if (row.source != null) {
                String value = row.source.get();
                moved |= !value.equals(row.value);
                row.value = value;
            }
        }
        return moved;
    }


    // Parses the row values back into the model
    private void harvestParams() {
        java.util.Arrays.fill(runwayTyped, Double.NaN);
        for (ParamRow row : paramRows) {
            if (row.kind == 0 && row.sink != null) {
                Double parsed = parse(row.value);
                row.sink.accept(parsed == null ? Double.NaN : parsed);
            }
        }
        double sx = runwayTyped[0], sz = runwayTyped[1], ex = runwayTyped[2], ez = runwayTyped[3];
        double ra = runwayTyped[4];
        runwayIn = !Double.isNaN(sx) && !Double.isNaN(sz) && !Double.isNaN(ex) && !Double.isNaN(ez)
                ? new FlightInput.Runway(sx, sz, ex, ez, Double.isNaN(ra) ? 64.0 : ra) : null;
    }

    private static double orKeep(double parsed, double keep) {
        return Double.isNaN(parsed) ? keep : parsed;
    }

    public void refresh(Autopilot2Networking.UiPayload payload) {
        String ioBefore = ioSignature();
        acceptStatus(payload);
        if (messageBox != null && messageBox.whileTuning && mode != ApMode.AUTOTUNE) {
            messageBox = null; // tune ended by itself
        }
        // only a text field being edited may block a refresh
        boolean noFocus = !(getFocused() instanceof EditBox);

        boolean ioChanged = !ioBefore.equals(ioSignature());
        if (!routeDirty && (tab != TAB_PLAN || noFocus)) {
            List<FlightInput.Waypoint> before = new ArrayList<>(waypoints);
            acceptRoute(payload);
            if (tab == TAB_PLAN && !before.equals(waypoints)) {
                rebuild();
            }
        }
        if (!paramsDirty) {
            acceptParams(payload);

            boolean moved = reloadParamValues();
            paramsStale = tab == TAB_PARAMS && (paramsStale || moved);
            if (paramsStale && noFocus && dropMenu == null) {
                paramsStale = false;
                rebuild();
                return;
            }
        }
        if (ioChanged && tab == TAB_IO && noFocus) {
            rebuild();
        }
    }

    // layout

    @Override
    protected void init() {
        fitCanvas();
        winX0 = Mth.clamp((width - 320) / 8 + 6, 6, 48);
        winY0 = Mth.clamp((height - 240) / 6 + 6, 6, 36);
        winX1 = width - winX0;
        winY1 = height - winY0;
        int pad = winX1 - winX0 >= 640 ? 8 : 4;
        bodyX0 = winX0 + pad;
        bodyX1 = winX1 - pad;
        navY = winY0 + HEADER_H;
        bodyY0 = navY + NAV_H;
        bodyY1 = winY1 - pad;
        navButton(TAB_DATA, "data", MissionUi.ICON_DATA);
        navButton(TAB_PLAN, "plan", MissionUi.ICON_PLAN);
        navButton(TAB_PARAMS, "params", MissionUi.ICON_PARAMS);
        navButton(TAB_IO, "io", MissionUi.ICON_IO);
        switch (tab) {
            case TAB_DATA -> initData();
            case TAB_PLAN -> initPlan();
            case TAB_PARAMS -> initParams();
            default -> initIo();
        }
        if (messageBox != null) {
            messageBox.layout();
        }
    }

    private void navButton(int index, String name, int icon) {
        addRenderableWidget(new NavButton(index, bodyX0 + index * (NAV_W + NAV_GAP),
                Lang.tr("gui.ap.tab." + name), icon));
    }

    // top navbar
    private final class NavButton extends AbstractButton {

        private final int index;
        private final int icon;

        NavButton(int index, int x, Component label, int icon) {
            super(x, navY, NAV_W, NAV_H, label);
            this.index = index;
            this.icon = icon;
        }

        @Override
        public void onPress() {
            if (tab != index) {
                switchTab(index);
            }
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            int x0 = getX();
            int y0 = getY();
            boolean open = tab == index;
            if (open) {
                g.fill(x0, y0, x0 + width, y0 + height, MissionUi.CONTROL);
                g.fill(x0, y0, x0 + width, y0 + 1, MissionUi.GREEN);
            } else if (isHoveredOrFocused()) {
                g.fill(x0, y0, x0 + width, y0 + height, 0xFF343536);
            }
            Component label = getMessage();
            g.drawString(font, label, x0 + (width - font.width(label)) / 2, y0 + 3,
                    open ? MissionUi.GREEN : MissionUi.TEXT, false);
            MissionUi.icon(g, x0 + (width - MissionUi.ICON) / 2, y0 + 12, icon);
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            defaultButtonNarrationText(output);
        }
    }

    // status leds
    private void renderHeader(GuiGraphics g) {
        MissionUi.logo(g, bodyX0, winY0 + 3);
        Component physics = Lang.tr("gui.ap.led.physics");
        Component status = Lang.tr("gui.ap.led.status");
        int labelX = bodyX1 - Math.max(font.width(physics), font.width(status));
        int ledX = labelX - 3 - MissionUi.LED;
        ledRow(g, ledX, labelX, winY0 + 3, physics, hasShip ? MissionUi.LED_GREEN : MissionUi.LED_OFF);
        ledRow(g, ledX, labelX, winY0 + 12, status, statusLed());
    }

    private void ledRow(GuiGraphics g, int ledX, int labelX, int y, Component label, int state) {
        MissionUi.led(g, ledX, y, state);
        g.drawString(font, label, labelX, y, MissionUi.TEXT, false);
    }

    private int statusLed() {
        return switch (mode) {
            case OFF -> MissionUi.LED_OFF;
            case RECOVER -> MissionUi.LED_RED;
            case AUTOTUNE -> Util.getMillis() % 1000 < 500 ? MissionUi.LED_GREEN : MissionUi.LED_OFF;
            default -> MissionUi.LED_GREEN;
        };
    }

    // text fit
    private String fit(Component text, int maxWidth) {
        return font.plainSubstrByWidth(text.getString(), Math.max(0, maxWidth));
    }

    private void switchTab(int newTab) {
        pushDirty();
        tab = newTab;
        map = newTab == TAB_DATA ? dataMap : planMap;
        rebuild();
    }

    private void rebuild() {
        clearFocus();
        dropMenu = null;
        savePending();
        clearWidgets();
        init();
    }

    private void savePending() {
        if (defAltBox != null) {
            pDefAlt = defAltBox.getValue();
            pWpRadius = wpRadiusBox.getValue();
        }
        if (fileNameBox != null) {
            pFileName = fileNameBox.getValue();
        }
        defAltBox = null;
        wpRadiusBox = null;
        fileNameBox = null;
    }

    private void pushRoute() {
        PacketDistributor.sendToServer(new Autopilot2Networking.SaveRoutePayload(pos, new ArrayList<>(waypoints)));
        routeDirty = false;
    }

    private void pushDirty() {
        if (routeDirty) {
            pushRoute();
        }
        if (paramsDirty) {
            harvestParams();
            sendParams();
            paramsDirty = false;
        }
    }

    @Override
    public void onClose() {
        pushDirty();
        super.onClose();
    }

    @Override
    public void removed() {
        super.removed();
        Ap2MapCache.leave();
    }

    private void drawScrollbar(GuiGraphics g, int x, int y0, int y1, int scroll, int visible, int total) {
        if (total <= visible) {
            return;
        }
        g.fill(x, y0, x + 4, y1, 0xFF333435);
        int thumbH = Math.max(12, (y1 - y0) * visible / total);
        int thumbY = y0 + (y1 - y0 - thumbH) * scroll / (total - visible);
        g.fill(x, thumbY, x + 4, thumbY + thumbH, 0xFF6A6C6E);
    }

    // DATA tab

    private void initData() {
        // a quarter of the window as long as the tapes still fit around the horizon
        dataSplitX = bodyX0 + Math.max((bodyX1 - bodyX0) / 4, DATA_COLUMN_MIN);
        hudY1 = (bodyY0 + bodyY1) / 2;
        int tabsY = hudY1 + 1;
        panelY0 = tabsY + PANEL_TAB_H;
        int columnW = dataSplitX - bodyX0 - 1;
        int tabW = columnW / 2;
        addRenderableWidget(new PanelTab(PANEL_MODES, bodyX0 + 1, tabsY, tabW, Lang.tr("gui.ap.data.modes")));
        addRenderableWidget(new PanelTab(PANEL_LOG, bodyX0 + 1 + tabW, tabsY, columnW - tabW,
                Lang.tr("gui.ap.tune_log")));
        if (dataPanel == PANEL_MODES) {
            initModes();
        }
        mapX0 = dataSplitX + 1;
        mapY0 = bodyY0 + 1;
        mapX1 = bodyX1 - 1;
        mapY1 = bodyY1 - 1 - STRIP_H;
        openMapView();
        initMapStrip();
    }

    private void initMapStrip() {
        int targetX = mapX1 - 2 - TARGET_BUTTON;
        int sliderW = Mth.clamp((mapX1 - mapX0) / 5, 32, 110);
        sliderX = targetX - 4 - sliderW;
        addRenderableWidget(new ZoomSlider(sliderX, mapY1 + 3, sliderW, STRIP_H - 5));
        addRenderableWidget(new TargetButton(targetX, mapY1 + 2));
    }

    private void initModes() {
        int x0 = bodyX0 + 4;
        int x1 = dataSplitX - 3;
        int y0 = panelY0 + 3;
        int gap = 2;
        int h = Mth.clamp((bodyY1 - 3 - 11 - y0 - 4 * gap) / 5, 12, 22);
        int w = (x1 - x0 - gap) / 2;
        int x2 = x1 - w;
        addRenderableWidget(new ModeButton(x0, y0, x1 - x0, h, ApMode.OFF));
        addRenderableWidget(new ModeButton(x0, y0 + h + gap, w, h, ApMode.FBWA));
        addRenderableWidget(new ModeButton(x2, y0 + h + gap, w, h, ApMode.FBWB));
        addRenderableWidget(new ModeButton(x0, y0 + 2 * (h + gap), w, h, ApMode.AUTO));
        addRenderableWidget(new ModeButton(x2, y0 + 2 * (h + gap), w, h, ApMode.LAND));
        addRenderableWidget(new ModeButton(x0, y0 + 3 * (h + gap), w, h, ApMode.LOITER));
        addRenderableWidget(new ModeButton(x2, y0 + 3 * (h + gap), w, h, ApMode.TAKEOFF));
        addRenderableWidget(new ModeButton(x0, y0 + 4 * (h + gap), x1 - x0, h, ApMode.AUTOTUNE));
        phaseY = y0 + 5 * (h + gap) + 1;
    }

    // mode unavailable
    private String blockedBy(ApMode target) {
        if (target == ApMode.AUTO && pointCount() == 0) {
            return "gui.ap.box.no_route";
        }
        if (target == ApMode.LAND && runwayIn == null) {
            return "gui.ap.box.no_runway";
        }
        return null;
    }

    private void requestMode(ApMode target) {
        String blocked = blockedBy(target);
        if (blocked != null) {
            openMessageBox(new MessageBox(Lang.tr(blocked), Lang.tr("gui.ap.box.ok"), null, null, false));
        } else if (target == ApMode.AUTOTUNE) {
            sendMode(target);
        } else {
            leaveTune(() -> sendMode(target));
        }
    }

    // whatever ends a running tune asks first
    private void leaveTune(Runnable leave) {
        if (mode == ApMode.AUTOTUNE) {
            openMessageBox(new MessageBox(Lang.tr("gui.ap.box.tune_busy"), Lang.tr("gui.ap.box.abort"),
                    leave, Lang.tr("gui.ap.box.cancel"), true));
        } else {
            leave.run();
        }
    }

    // guided mode target click for XZ and messagebox for alt
    private void askFlyTo(double x, double z) {
        flyX = x;
        flyZ = z;
        openMessageBox(new MessageBox(Lang.tr("gui.ap.box.fly_to"), String.valueOf(Math.round(liveAlt)),
                alt -> leaveTune(() -> PacketDistributor.sendToServer(
                        new Autopilot2Networking.FlyToPayload(pos, x, alt, z)))));
    }

    private int pointCount() {
        return (int) waypoints.stream().filter(FlightInput.Waypoint::isPoint).count();
    }

    private void sendMode(ApMode target) {
        PacketDistributor.sendToServer(new Autopilot2Networking.SetModePayload(pos, target.ordinal()));
    }

    private void openMessageBox(MessageBox box) {
        messageBox = box;
        box.layout();
    }

    private final class PanelTab extends AbstractButton {

        private final int index;

        PanelTab(int index, int x, int y, int w, Component label) {
            super(x, y, w, PANEL_TAB_H, label);
            this.index = index;
        }

        @Override
        public void onPress() {
            if (dataPanel != index) {
                dataPanel = index;
                rebuild();
            }
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            boolean open = dataPanel == index;
            if (open) {
                g.fill(getX(), getY(), getX() + width, getY() + height, MissionUi.CONTROL);
                g.fill(getX(), getY(), getX() + width, getY() + 1, MissionUi.GREEN);
            } else if (isHovered()) {
                g.fill(getX(), getY(), getX() + width, getY() + height, 0xFF343536);
            }
            String label = fit(getMessage(), width - 2);
            g.drawString(font, label, getX() + (width - font.width(label)) / 2, getY() + 3,
                    open ? MissionUi.GREEN : MissionUi.TEXT, false);
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            defaultButtonNarrationText(output);
        }
    }

    private final class ModeButton extends AbstractButton {

        private final ApMode target;

        ModeButton(int x, int y, int w, int h, ApMode target) {
            super(x, y, w, h, Lang.tr(switch (target) {
                case AUTO -> "gui.ap.auto";
                case LAND -> "gui.ap.rtl";
                default -> "gui.ap.btn." + target.name().toLowerCase(java.util.Locale.ROOT);
            }));
            this.target = target;
        }

        @Override
        public void onPress() {
            requestMode(target);
        }

        // autotune check on right button
        @Override
        public boolean mouseClicked(double mouseX, double mouseY, int button) {
            if (target == ApMode.AUTOTUNE && button == 1 && active && visible && clicked(mouseX, mouseY)) {
                playDownSound(net.minecraft.client.Minecraft.getInstance().getSoundManager());
                PacketDistributor.sendToServer(new Autopilot2Networking.VerifyOnlyPayload(pos));
                return true;
            }
            return super.mouseClicked(mouseX, mouseY, button);
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            int look = mode == target ? MissionUi.BUTTON_ON
                    : blockedBy(target) != null ? MissionUi.BUTTON_BLOCKED
                    : isHovered() ? MissionUi.BUTTON_HOVER : MissionUi.BUTTON_READY;
            MissionUi.button(g, font, getX(), getY(), width, height, getMessage(), look);
            if (target == ApMode.AUTOTUNE && isHovered()) {
                hint = Lang.tr("gui.ap.autotune_tooltip");
            }
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            defaultButtonNarrationText(output);
        }
    }

    // button
    private final class MissionButton extends AbstractButton {

        private final Runnable press;

        MissionButton(int x, int y, int w, int h, Component label, Runnable press) {
            super(x, y, w, h, label);
            this.press = press;
        }

        MissionButton(Component label, Runnable press) {
            this(0, 0, buttonWidth(label), BOX_BUTTON_H, label, press);
        }

        @Override
        public void onPress() {
            press.run();
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            MissionUi.button(g, font, getX(), getY(), width, height, getMessage(),
                    isHovered() ? MissionUi.BUTTON_HOVER : MissionUi.BUTTON_READY);
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            defaultButtonNarrationText(output);
        }
    }

    // messagebox
    private final class MessageBox {

        private final Component text;
        private final boolean whileTuning;
        private final MissionButton confirm;
        private final MissionButton cancel;
        private final EditBox field;
        private List<FormattedCharSequence> lines = List.of();
        private int x0, y0, x1, y1;
        private int textX;

        MessageBox(Component text, Component confirmLabel, Runnable onConfirm, Component cancelLabel,
                boolean whileTuning) {
            this.text = text;
            this.whileTuning = whileTuning;
            field = null;
            confirm = new MissionButton(confirmLabel, () -> {
                messageBox = null;
                if (onConfirm != null) {
                    onConfirm.run();
                }
            });
            cancel = cancelLabel == null ? null : new MissionButton(cancelLabel, () -> messageBox = null);
        }

        MessageBox(Component text, String value, java.util.function.DoubleConsumer onConfirm) {
            this.text = text;
            whileTuning = false;
            field = numberField(0, 0, BOX_FIELD_W, value);
            field.setHighlightPos(0);
            field.setFocused(true);
            confirm = new MissionButton(Lang.tr("gui.ap.box.ok"), () -> {
                Double number = parse(field.getValue());
                if (number != null) {
                    messageBox = null;
                    onConfirm.accept(number);
                }
            });
            cancel = new MissionButton(Lang.tr("gui.ap.box.cancel"), () -> messageBox = null);
        }

        void layout() {
            int margin = 8;
            int gap = 4;
            int fieldW = field != null ? gap + BOX_FIELD_W : 0;
            lines = font.split(text, Math.min(210, winX1 - winX0 - 2 * margin - 16) - fieldW);
            int textW = 0;
            for (FormattedCharSequence line : lines) {
                textW = Math.max(textW, font.width(line));
            }
            int buttonsW = confirm.getWidth() + (cancel != null ? gap + cancel.getWidth() : 0);
            int w = Math.max(textW + fieldW, buttonsW) + 2 * margin;
            int rowH = field != null ? FIELD_H : lines.size() * 10;
            int h = margin + rowH + 4 + BOX_BUTTON_H + margin;
            x0 = (winX0 + winX1 - w) / 2;
            y0 = (winY0 + winY1 - h) / 2;
            x1 = x0 + w;
            y1 = y0 + h;
            textX = (x0 + x1 - textW - fieldW) / 2;
            if (field != null) {
                field.setPosition(textX + textW + gap, y0 + margin);
            }
            int buttonX = (x0 + x1 - buttonsW) / 2;
            int buttonY = y1 - margin - BOX_BUTTON_H;
            confirm.setPosition(buttonX, buttonY);
            if (cancel != null) {
                cancel.setPosition(buttonX + confirm.getWidth() + gap, buttonY);
            }
        }

        void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            g.fill(winX0, winY0, winX1, winY1, 0x90000000);
            g.fill(x0, y0, x1, y1, MissionUi.BACKGROUND);
            drawFrame(g, x0 - 1, y0 - 1, x1 + 1, y1 + 1, 0xFF000000);
            drawFrame(g, x0, y0, x1, y1, MissionUi.CONTROL);
            g.fill(x0, y0, x1, y0 + 1, MissionUi.GREEN);
            int y = y0 + 8 + (field != null ? (FIELD_H - 7) / 2 : 0);
            for (FormattedCharSequence line : lines) {
                int x = field != null ? textX : (x0 + x1 - font.width(line)) / 2;
                g.drawString(font, line, x, y, MissionUi.TEXT, false);
                y += 10;
            }
            if (field != null) {
                field.render(g, mouseX, mouseY, partialTick);
            }
            confirm.render(g, mouseX, mouseY, partialTick);
            if (cancel != null) {
                cancel.render(g, mouseX, mouseY, partialTick);
            }
        }

        void mouseClicked(double mouseX, double mouseY, int button) {
            if (field != null && field.mouseClicked(mouseX, mouseY, button)) {
                return;
            }
            if (!confirm.mouseClicked(mouseX, mouseY, button) && cancel != null) {
                cancel.mouseClicked(mouseX, mouseY, button);
            }
        }

        void keyPressed(int key, int scanCode, int modifiers) {
            if (key == GLFW.GLFW_KEY_ESCAPE) {
                messageBox = null;
            } else if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
                confirm.onPress();
            } else if (field != null) {
                field.keyPressed(key, scanCode, modifiers);
            }
        }

        void charTyped(char codePoint, int modifiers) {
            if (field != null) {
                field.charTyped(codePoint, modifiers);
            }
        }
    }

    private final class ZoomSlider extends AbstractSliderButton {

        ZoomSlider(int x, int y, int w, int h) {
            super(x, y, w, h, Component.empty(), zoomPosition());
        }

        @Override
        protected void updateMessage() {
        }

        @Override
        protected void applyValue() {
            map.scale = MAP_MIN_SCALE * Math.pow(MAP_MAX_SCALE / MAP_MIN_SCALE, value);
        }

        @Override
        public void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            value = zoomPosition();            // the wheel moves it as well
            int mid = getY() + height / 2;
            int knob = getX() + 4 + (int) (value * (width - 8));
            g.fill(getX(), mid, knob, mid + 1, MissionUi.GREEN);
            g.fill(knob, mid, getX() + width, mid + 1, 0xFF6A6C6E);
            g.fill(knob - 2, getY(), knob + 3, getY() + height, isHovered() ? MissionUi.GREEN : MissionUi.TEXT);
            drawFrame(g, knob - 2, getY(), knob + 3, getY() + height, 0xFF1C1D1E);
        }
    }

    private double zoomPosition() {
        return Math.log(map.scale / MAP_MIN_SCALE) / Math.log(MAP_MAX_SCALE / MAP_MIN_SCALE);
    }

    // map pan
    private final class TargetButton extends AbstractButton {

        TargetButton(int x, int y) {
            super(x, y, TARGET_BUTTON, TARGET_BUTTON, Component.empty());
        }

        @Override
        public void onPress() {
            if (tab == TAB_DATA) {
                follow = true;
            } else {
                map.camX = liveX;
                map.camZ = liveZ;
            }
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            if (isHovered()) {
                g.fill(getX(), getY(), getX() + width, getY() + height, MissionUi.CONTROL);
            }
            boolean lit = tab == TAB_DATA && follow;
            drawFrame(g, getX(), getY(), getX() + width, getY() + height, lit ? MissionUi.GREEN : MissionUi.CONTROL);
            MissionUi.target(g, getX() + 1, getY() + 1);
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            defaultButtonNarrationText(output);
        }
    }

    private void renderData(GuiGraphics g) {
        recomputeReachability();
        if (follow) {
            map.camX = liveX;
            map.camZ = liveZ;
        }
        renderMap(g);
        renderMapStrip(g);
        List<MissionHud.Status> status = List.of(
                runwayIn != null
                        ? new MissionHud.Status(Lang.tr("gui.ap.data.runway_ok"), MissionHud.WHITE)
                        : new MissionHud.Status(Lang.tr("gui.ap.data.runway_none"), MissionHud.RED),
                pointCount() == 0
                        ? new MissionHud.Status(Lang.tr("gui.ap.data.no_route"), MissionHud.RED)
                        : new MissionHud.Status(Lang.tr("gui.ap.data.waypoint",
                                Math.min(wpIndex + 1, pointCount()), pointCount()), MissionHud.WHITE),
                new MissionHud.Status(mode.label(), mode == ApMode.OFF ? MissionHud.RED : MissionHud.WHITE));
        MissionHud.draw(g, font, bodyX0 + 1, bodyY0 + 1, dataSplitX, hudY1, liveRoll, livePitch,
                Math.toDegrees(liveYaw), liveSpeed, liveAlt, status, warnings());
        g.fill(dataSplitX, bodyY0, dataSplitX + 1, bodyY1, MissionUi.CONTROL);
        g.fill(bodyX0, hudY1, dataSplitX, hudY1 + 1, MissionUi.CONTROL);
        if (dataPanel == PANEL_MODES) {
            renderPhase(g);
        } else {
            renderTuneLog(g);
        }
    }

    private List<Component> warnings() {
        List<Component> lines = new ArrayList<>();
        if (!hasShip) {
            lines.add(Lang.tr("gui.ap.no_ship"));
        }
        if (dropActive) {
            lines.add(Lang.tr("gui.ap.drop_active"));
        }
        if (needRetune) {
            lines.add(Lang.tr("gui.ap.need_retune"));
        }
        if (liftExcess) {
            lines.add(Lang.tr("gui.ap.lift_excess"));
        }
        return lines;
    }

    private void renderMapStrip(GuiGraphics g) {
        g.fill(mapX0, mapY1, mapX1, bodyY1 - 1, MissionUi.BACKGROUND);
        g.fill(mapX0, mapY1, mapX1, mapY1 + 1, MissionUi.CONTROL);
        double step = gridStep();
        int barW = (int) Math.round(step * map.scale);
        int x = mapX0 + 4;
        int y = mapY1 + 1 + (STRIP_H - 1) / 2;
        g.fill(x, y, x + barW, y + 1, MissionUi.TEXT);
        g.fill(x, y - 2, x + 1, y + 3, MissionUi.TEXT);
        g.fill(x + barW - 1, y - 2, x + barW, y + 3, MissionUi.TEXT);
        Component scale = Lang.tr("gui.ap.plan.grid", String.format("%.0f", step));
        int textX = x + barW + 4;
        g.drawString(font, scale, textX, y - 3, MissionUi.TEXT, false);
        stripTextEnd = textX + font.width(scale);
        Component zoomLabel = Lang.tr("gui.ap.data.zoom");
        int labelX = sliderX - 4 - font.width(zoomLabel);
        if (labelX > textX + font.width(scale) + 6) {
            g.drawString(font, zoomLabel, labelX, y - 3, LABEL, false);
        }
    }

    private void renderPhase(GuiGraphics g) {
        int x = bodyX0 + 4;
        int y = phaseY;
        for (FormattedCharSequence line : font.split(phase, dataSplitX - 3 - x)) {
            if (y + 8 > bodyY1 - 2) {
                return;
            }
            g.drawString(font, line, x, y, LABEL, false);
            y += 10;
        }
    }

    private record LogRow(FormattedCharSequence text, int color) {
    }

    private int logWidth() {
        return dataSplitX - bodyX0 - 14;
    }

    private int visibleLogRows() {
        return Math.max(1, (bodyY1 - 3 - (panelY0 + 14)) / 10);
    }

    private List<LogRow> logRows() {
        List<LogRow> rows = new ArrayList<>();
        for (Component entry : tuneLog) {
            // colored by which verdict the line carries
            int color = mentions(entry, ACCEPTED_KEYS) ? 0xFF77DD77
                    : mentions(entry, REJECTED_KEYS) ? 0xFFFFAA66 : 0xFFBBBBBB;
            for (FormattedCharSequence row : font.split(entry, logWidth())) {
                rows.add(new LogRow(row, color));
            }
        }
        return rows;
    }

    // autotune status label
    private void renderTuneLog(GuiGraphics g) {
        int x = bodyX0 + 4;
        int y = panelY0 + 3;
        boolean done = tunedRates && tunedSpeed;
        g.drawString(font, fit(Lang.tr(done ? "gui.ap.tune_done" : tunedRates ? "gui.ap.tune_partial"
                : "gui.ap.tune_none"), logWidth()), x, y, done ? 0xFF77DD77 : 0xFFFFCC55, false);
        y += 11;
        List<LogRow> rows = logRows();
        int visible = visibleLogRows();
        logScroll = Mth.clamp(logScroll, 0, Math.max(0, rows.size() - visible));
        int first = Math.max(0, rows.size() - visible - logScroll);
        for (int i = 0; i < visible && first + i < rows.size(); i++) {
            LogRow row = rows.get(first + i);
            g.drawString(font, row.text(), x, y + i * 10, row.color(), false);
        }
        drawScrollbar(g, dataSplitX - 7, y, y + visible * 10 - 2, first, visible, rows.size());
    }

    private static final java.util.Set<String> ACCEPTED_KEYS = java.util.Set.of(
            "createardunautics.tune.verdict.accepted", "createardunautics.tune.gyro.accepted");
    private static final java.util.Set<String> REJECTED_KEYS = java.util.Set.of(
            "createardunautics.tune.flag.aborted", "createardunautics.tune.verdict.rejected_repeat",
            "createardunautics.tune.verdict.rejected_revert");

    private static boolean mentions(Component text, java.util.Set<String> keys) {
        if (text.getContents() instanceof TranslatableContents translatable) {
            if (keys.contains(translatable.getKey())) {
                return true;
            }
            for (Object arg : translatable.getArgs()) {
                if (arg instanceof Component nested && mentions(nested, keys)) {
                    return true;
                }
            }
        }
        for (Component sibling : text.getSiblings()) {
            if (mentions(sibling, keys)) {
                return true;
            }
        }
        return false;
    }

    // PLAN tab

    private void initPlan() {
        sideX = bodyX1 - PLAN_SIDE_W;
        mapX0 = bodyX0 + 1;
        mapY0 = bodyY0 + 1;
        mapX1 = sideX;
        mapY1 = bodyY1 - 1 - STRIP_H;
        openMapView();
        initMapStrip();

        int x0 = sideX + 5;
        int x1 = bodyX1 - 4;
        int settingW = 56;
        sideRowY = bodyY0 + 4;
        wpRadiusBox = planField(x1 - settingW, sideRowY, settingW, pWpRadius);
        wpRadiusBox.setResponder(this::setPointRadius);
        defAltBox = planField(x1 - settingW, sideRowY + TABLE_ROW_H, settingW, pDefAlt);

        int buttonY = bodyY1 - 4 - BOX_BUTTON_H;
        int buttonW = (x1 - x0 - 2) / 2;
        addRenderableWidget(new MissionButton(x0, buttonY, buttonW, BOX_BUTTON_H,
                Lang.tr("gui.ap.plan.copy"), this::copyRoute));
        addRenderableWidget(new MissionButton(x1 - buttonW, buttonY, buttonW, BOX_BUTTON_H,
                Lang.tr("gui.ap.plan.paste"), this::pasteRoute));

        // number command X Z altitude move arrows delete and the scrollbar lane
        tableX1 = x1 - 6;
        int deleteX = tableX1 - 8;
        int moveX = deleteX - 8;
        colCmdX = x0 + 14;
        colXX = colCmdX + COMMAND_W + 2;
        colAltW = 38;
        colAltX = moveX - 2 - colAltW;
        colCoordW = (colAltX - 2 - colXX - 2) / 2;
        colZX = colXX + colCoordW + 2;
        wpListY = sideRowY + 2 * TABLE_ROW_H + 13;
        tableBottom = buttonY - 3;
        ioFields.clear();
        wpScroll = Mth.clamp(wpScroll, 0, Math.max(0, waypoints.size() - visibleWpRows()));
        int visible = visibleWpRows();
        for (int i = 0; i < visible && wpScroll + i < waypoints.size(); i++) {
            final int row = wpScroll + i;
            FlightInput.Waypoint wp = waypoints.get(row);
            int ry = wpListY + i * TABLE_ROW_H;
            int command = wp.command();
            addRenderableWidget(new DropBox(colCmdX, ry, COMMAND_W, commandLabels, () -> command,
                    picked -> setCommand(row, picked)));
            if (wp.isPoint()) {
                planField(colXX, ry, colCoordW, fmt(wp.x())).setResponder(s -> updateWp(row, 0, s));
                planField(colZX, ry, colCoordW, fmt(wp.z())).setResponder(s -> updateWp(row, 1, s));
            }
            boolean output = wp.command() == FlightInput.CMD_OUTPUT;
            EditBox last = planField(colAltX, ry, colAltW, output ? String.valueOf((int) wp.y()) : fmt(wp.y()));
            if (output) {
                last.setFilter(s -> s.matches("\\d{0,3}"));
                ioFields.add(last);
                paintIoField(last);
            }
            last.setResponder(s -> {
                updateWp(row, 2, s);
                if (output) {
                    paintIoField(last);
                }
            });
            RowButton up = new RowButton(moveX, ry, FIELD_H / 2, RowButton.UP, () -> moveRow(row, -1));
            up.active = row > 0;
            addRenderableWidget(up);
            RowButton down = new RowButton(moveX, ry + FIELD_H / 2, FIELD_H / 2, RowButton.DOWN, () -> moveRow(row, 1));
            down.active = row < waypoints.size() - 1;
            addRenderableWidget(down);
            addRenderableWidget(new RowButton(deleteX, ry, FIELD_H, RowButton.DELETE, () -> deleteRow(row)));
        }
    }

    private EditBox planField(int x, int y, int w, String value) {
        EditBox box = numberField(x, y, w, value);
        addRenderableWidget(box);
        return box;
    }

    private EditBox numberField(int x, int y, int w, String value) {
        EditBox box = new MissionField(x, y, w);
        box.setFilter(s -> s.isEmpty() || s.matches("-?\\d{0,7}([.,]\\d{0,3})?"));
        box.setValue(value);
        return box;
    }

    private void paintIoField(EditBox box) {
        Double index = parse(box.getValue());
        box.setTextColor(index != null && findIo(index.intValue()) != null ? MissionUi.TEXT : 0xFFFF6666);
    }

    private final class MissionField extends EditBox {

        private static final int INSET = 4;

        MissionField(int x, int y, int w) {
            super(font, x, y, w, FIELD_H, Component.empty());
            setBordered(false);
            setTextColor(MissionUi.TEXT);
        }

        @Override
        public int getInnerWidth() {
            return width - 2 * INSET;
        }

        @Override
        public void onClick(double mouseX, double mouseY) {
            super.onClick(mouseX - INSET, mouseY);
        }

        @Override
        public void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            MissionUi.field(g, getX(), getY(), width, height, isFocused(), isHovered());
            // without its own border the box draws from the corner so the inset comes from here
            g.pose().pushPose();
            g.pose().translate(INSET, (height - 8) / 2, 0.0F);
            super.renderWidget(g, mouseX, mouseY, partialTick);
            g.pose().popPose();
        }
    }

    // dropdown closed
    private final class DropBox extends AbstractButton {

        private final List<Component> options;
        private final java.util.function.IntSupplier current;
        private final java.util.function.IntConsumer pick;

        DropBox(int x, int y, int w, List<Component> options, java.util.function.IntSupplier current,
                java.util.function.IntConsumer pick) {
            super(x, y, w, FIELD_H, options.get(current.getAsInt()));
            this.options = options;
            this.current = current;
            this.pick = pick;
        }

        @Override
        public void onPress() {
            dropMenu = new DropMenu(this);
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            MissionUi.field(g, getX(), getY(), width, height, dropMenu != null && dropMenu.box == this, isHovered());
            g.drawString(font, fit(options.get(current.getAsInt()), width - 13), getX() + 3,
                    getY() + (height - 7) / 2, MissionUi.TEXT, false);
            int cx = getX() + width - 6;
            int cy = getY() + (height - 3) / 2;
            for (int i = 0; i < 3; i++) {
                g.fill(cx - 2 + i, cy + i, cx + 3 - i, cy + i + 1, MissionUi.GREEN);
            }
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            defaultButtonNarrationText(output);
        }
    }

    // open dropdown
    private final class DropMenu {

        private static final int ITEM_H = 12;

        private final DropBox box;
        private final int x0, y0, x1, y1;

        DropMenu(DropBox box) {
            this.box = box;
            int h = box.options.size() * ITEM_H + 2;
            int below = box.getY() + box.getHeight();
            x0 = box.getX();
            x1 = x0 + box.getWidth();
            y0 = below + h <= (tab == TAB_PARAMS ? paramStripY : bodyY1) ? below : box.getY() - h;
            y1 = y0 + h;
        }

        private int itemAt(double mouseX, double mouseY) {
            boolean inside = mouseX >= x0 && mouseX < x1 && mouseY >= y0 + 1 && mouseY < y1 - 1;
            return inside ? (int) (mouseY - y0 - 1) / ITEM_H : -1;
        }

        void render(GuiGraphics g, int mouseX, int mouseY) {
            g.fill(x0, y0, x1, y1, MissionUi.FIELD);
            drawFrame(g, x0, y0, x1, y1, MissionUi.GREEN);
            int hovered = itemAt(mouseX, mouseY);
            int current = box.current.getAsInt();
            for (int i = 0; i < box.options.size(); i++) {
                int y = y0 + 1 + i * ITEM_H;
                if (i == hovered) {
                    g.fill(x0 + 1, y, x1 - 1, y + ITEM_H, MissionUi.CONTROL);
                }
                g.drawString(font, box.options.get(i), x0 + 3, y + 3, i == current ? MissionUi.GREEN : MissionUi.TEXT, false);
            }
        }

        void mouseClicked(double mouseX, double mouseY) {
            int item = itemAt(mouseX, mouseY);
            if (item >= 0) {
                box.pick.accept(item);
            }
        }
    }

    private final class RowButton extends AbstractButton {

        static final int UP = 0;
        static final int DOWN = 1;
        static final int DELETE = 2;

        private final int glyph;
        private final Runnable press;
        private java.util.function.BooleanSupplier shownWhile;

        RowButton(int x, int y, int h, int glyph, Runnable press) {
            super(x, y, glyph == DELETE ? 8 : 7, h, Component.empty());
            this.glyph = glyph;
            this.press = press;
        }

        @Override
        public void onPress() {
            press.run();
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            if (shownWhile != null) {
                active = shownWhile.getAsBoolean();
                if (!active) {
                    return;
                }
            }
            int color = !active ? MissionUi.CONTROL
                    : !isHovered() ? 0xFF8C8E90
                    : glyph == DELETE ? 0xFFFF5A4F : MissionUi.GREEN;
            int cx = getX() + width / 2;
            int cy = getY() + height / 2;
            if (glyph == DELETE) {
                for (int i = -2; i <= 2; i++) {
                    g.fill(cx + i, cy + i, cx + i + 1, cy + i + 1, color);
                    g.fill(cx + i, cy - i, cx + i + 1, cy - i + 1, color);
                }
                return;
            }
            for (int i = 0; i < 3; i++) {
                int y = glyph == UP ? cy - 1 + i : cy + 1 - i;
                g.fill(cx - i, y, cx + i + 1, y + 1, color);
            }
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            defaultButtonNarrationText(output);
        }
    }

    private void routeChanged() {
        routeDirty = true;
        routeIdle = 0;
    }

    private void setCommand(int row, int command) {
        FlightInput.Waypoint wp = waypoints.get(row);
        if (wp.command() == command) {
            return;
        }
        double y = wp.y();
        if (command == FlightInput.CMD_OUTPUT) {
            y = ioRows.isEmpty() ? 1 : ioRows.get(0).index();
        } else if (wp.command() == FlightInput.CMD_OUTPUT) {
            y = orDefault(parse(defAltBox != null ? defAltBox.getValue() : pDefAlt), 80.0);
        }
        waypoints.set(row, new FlightInput.Waypoint(wp.x(), y, wp.z(), wp.radius(), command));
        routeChanged();
        rebuild();
    }

    private void moveRow(int row, int by) {
        java.util.Collections.swap(waypoints, row, row + by);
        routeChanged();
        rebuild();
    }

    private void deleteRow(int row) {
        waypoints.remove(row);
        routeChanged();
        rebuild();
    }

    private void setPointRadius(String value) {
        Double parsed = parse(value);
        if (parsed == null) {
            return;
        }
        double radius = Math.max(3.0, parsed);
        for (int i = 0; i < waypoints.size(); i++) {
            FlightInput.Waypoint wp = waypoints.get(i);
            waypoints.set(i, new FlightInput.Waypoint(wp.x(), wp.y(), wp.z(), radius, wp.command()));
        }
        routeChanged();
    }

    private void copyRoute() {
        StringBuilder text = new StringBuilder(ROUTE_HEADER).append('\n');
        for (FlightInput.Waypoint wp : waypoints) {
            text.append(switch (wp.command()) {
                case FlightInput.CMD_TAKEOFF -> "TAKEOFF " + Lang.num("%.1f", wp.y());
                case FlightInput.CMD_OUTPUT -> "OUTPUT " + (int) wp.y();
                default -> "WP " + Lang.num("%.1f", wp.x()) + ' ' + Lang.num("%.1f", wp.z()) + ' '
                        + Lang.num("%.1f", wp.y()) + ' ' + Lang.num("%.1f", wp.radius());
            }).append('\n');
        }
        minecraft.keyboardHandler.setClipboard(text.toString());
    }

    private void pasteRoute() {
        List<FlightInput.Waypoint> route = parseRoute(minecraft.keyboardHandler.getClipboard());
        if (route == null) {
            openMessageBox(new MessageBox(Lang.tr("gui.ap.box.no_clipboard_route"), Lang.tr("gui.ap.box.ok"),
                    null, null, false));
            return;
        }
        waypoints.clear();
        waypoints.addAll(route);
        wpScroll = 0;
        routeChanged();
        rebuild();
    }

    private static List<FlightInput.Waypoint> parseRoute(String text) {
        String[] lines = text.strip().split("\\R");
        if (!lines[0].strip().equals(ROUTE_HEADER)) {
            return null;
        }
        List<FlightInput.Waypoint> route = new ArrayList<>();
        try {
            for (int i = 1; i < lines.length && route.size() < MAX_ROWS; i++) {
                String[] cells = lines[i].strip().split("\\s+");
                route.add(switch (cells[0]) {
                    case "WP" -> new FlightInput.Waypoint(Double.parseDouble(cells[1]), Double.parseDouble(cells[3]),
                            Double.parseDouble(cells[2]), Math.max(3.0, Double.parseDouble(cells[4])));
                    case "TAKEOFF" -> new FlightInput.Waypoint(0, Double.parseDouble(cells[1]), 0, 12,
                            FlightInput.CMD_TAKEOFF);
                    case "OUTPUT" -> new FlightInput.Waypoint(0, Integer.parseInt(cells[1]), 0, 12,
                            FlightInput.CMD_OUTPUT);
                    default -> throw new NumberFormatException(cells[0]);
                });
            }
        } catch (NumberFormatException | ArrayIndexOutOfBoundsException e) {
            return null;
        }
        return route;
    }

    private void openMapView() {
        if (map.ready) {
            return;
        }
        List<FlightInput.Waypoint> points = FlightInput.points(waypoints);
        if (!Double.isNaN(planeYaw) || planeX != 0 || planeZ != 0) {
            map.camX = planeX;
            map.camZ = planeZ;
        } else if (!points.isEmpty()) {
            map.camX = points.get(0).x();
            map.camZ = points.get(0).z();
        } else if (minecraft != null && minecraft.player != null) {
            map.camX = minecraft.player.getX();
            map.camZ = minecraft.player.getZ();
        }
        // open showing about 3000 blocks across
        map.scale = Math.max(0.05, (mapX1 - mapX0) / 3000.0);
        map.ready = true;
    }

    private int visibleWpRows() {
        return Math.max(1, (tableBottom - wpListY) / TABLE_ROW_H);
    }

    private void updateWp(int idx, int axis, String value) {
        Double v = parse(value);
        if (v == null || idx >= waypoints.size()) {
            return;
        }
        FlightInput.Waypoint wp = waypoints.get(idx);
        waypoints.set(idx, new FlightInput.Waypoint(
                axis == 0 ? v : wp.x(),
                axis == 2 ? v : wp.y(),
                axis == 1 ? v : wp.z(),
                wp.radius(),
                wp.command()));
        routeChanged();
    }

    private void addWaypoint(double x, double z) {
        if (waypoints.size() >= MAX_ROWS) {
            return;
        }
        double altV = orDefault(parse(defAltBox != null ? defAltBox.getValue() : pDefAlt), 80.0);
        double radius = Math.max(3.0, orDefault(parse(wpRadiusBox != null ? wpRadiusBox.getValue() : pWpRadius), 12.0));
        waypoints.add(new FlightInput.Waypoint(Math.floor(x), altV, Math.floor(z), radius));
        routeChanged();
        wpScroll = Math.max(0, waypoints.size() - visibleWpRows());
        rebuild();
    }

    private int sx(double wx) {
        return (int) ((mapX0 + mapX1) / 2.0 + (wx - map.camX) * map.scale);
    }

    private int sy(double wz) {
        return (int) ((mapY0 + mapY1) / 2.0 + (wz - map.camZ) * map.scale);
    }

    // learned turn radius or a guess while the aircraft is still untuned
    private double planTurnRadius() {
        double r = gains.length > 22 ? gains[22] : 0.0;
        return r > 5.0 ? r : 90.0;
    }

    private double planCruise() {
        double v = gains.length > 14 ? gains[14] : 0.0;
        return v > 3.0 ? v : 18.0;
    }

    private double planClimbMax() {
        double v = gains.length > 15 ? gains[15] : 0.0;
        return v > 0.3 ? v : 5.0;
    }

    private double planSinkMax() {
        double v = gains.length > 16 ? gains[16] : 0.0;
        return v > 0.3 ? v : 5.0;
    }

    // unreachable points flagged here
    private void recomputeReachability() {
        List<FlightInput.Waypoint> points = FlightInput.points(waypoints);
        int n = points.size();
        if (wpBad.length != n) {
            wpBad = new boolean[n];
        }
        java.util.Arrays.fill(wpBad, false);
        if (n < 2) {
            return;
        }
        double radius = planTurnRadius();
        double cruise = planCruise();
        for (int i = 1; i < n - 1; i++) {
            FlightInput.Waypoint a = points.get(i - 1);
            FlightInput.Waypoint b = points.get(i);
            FlightInput.Waypoint c = points.get(i + 1);
            double inX = b.x() - a.x();
            double inZ = b.z() - a.z();
            double outX = c.x() - b.x();
            double outZ = c.z() - b.z();
            double lenIn = Math.sqrt(inX * inX + inZ * inZ);
            double lenOut = Math.sqrt(outX * outX + outZ * outZ);
            if (lenIn < 0.01 || lenOut < 0.01) {
                wpBad[i + 1] = true;
                continue;
            }
            // the circle of the turn begun at this point
            double side = inX * outZ - inZ * outX >= 0.0 ? 1.0 : -1.0;
            double centreX = b.x() - side * radius * inZ / lenIn;
            double centreZ = b.z() + side * radius * inX / lenIn;
            double gapX = c.x() - centreX;
            double gapZ = c.z() - centreZ;
            if (Math.sqrt(gapX * gapX + gapZ * gapZ) < radius * 1.08) {
                wpBad[i + 1] = true;
            }
        }
        for (int i = 0; i < n - 1; i++) {
            FlightInput.Waypoint a = points.get(i);
            FlightInput.Waypoint b = points.get(i + 1);
            double dx = b.x() - a.x();
            double dz = b.z() - a.z();
            double leg = Math.sqrt(dx * dx + dz * dz);
            double time = leg / Math.max(cruise, 1.0);
            double dh = b.y() - a.y();
            double able = dh >= 0 ? planClimbMax() * time : planSinkMax() * time;
            if (Math.abs(dh) > able * 0.9) {
                wpBad[i + 1] = true;
            }
        }
        if (oneWay && n >= 2) {
            // the strike point needs a line the aircraft can fly into the target and room to settle onto it
            FlightInput.Waypoint prev = points.get(n - 2);
            FlightInput.Waypoint last = points.get(n - 1);
            double dx = last.x() - prev.x();
            double dz = last.z() - prev.z();
            double leg = Math.sqrt(dx * dx + dz * dz);
            double drop = prev.y() - last.y();
            double dive = Math.toDegrees(Math.atan2(Math.max(drop, 0.0), Math.max(leg, 1.0)));
            double cap = planDiveCapDeg();
            if (dive > cap || leg < Math.max(150.0, planCruise() * 4.0)
                    || drop < -planClimbMax() * (leg / Math.max(planCruise(), 1.0)) * 0.9) {
                wpBad[n - 1] = true;
            }
        }
    }


    // steepest dive strike mode can ask for as in FlightCore
    private double planDiveCapDeg() {
        double free = Mth.clamp(maxPitch * 2.2, 25.0, 70.0);
        if (gyroMode == FlightInput.GYRO_NONE || gyroMode == FlightInput.GYRO_DYNAMIC
                || gyroMode == FlightInput.GYRO_DYN_PITCH) {
            return free;
        }
        double freedom = Mth.clamp(gyroPitchStatic / 15.0, 0.05, 1.0);
        return Math.max(6.0, free * freedom);
    }

    private double gridStep() {
        double step = 32;
        while (step * map.scale < 28) {
            step *= 2;
        }
        return step;
    }

    // common components for DATA and PLAN maps
    private void renderMap(GuiGraphics g) {
        g.enableScissor(mapX0, mapY0, mapX1, mapY1);
        g.fill(mapX0, mapY0, mapX1, mapY1, 0xFF0E1216);

        int step = Ap2MapCache.stepForScale(map.scale);
        int tileWorld = Ap2MapCache.tileWorldSize(step);
        double halfW = (mapX1 - mapX0) / 2.0 / map.scale;
        double halfH = (mapY1 - mapY0) / 2.0 / map.scale;
        int firstTx = (int) Math.floorDiv((long) Math.floor(map.camX - halfW), tileWorld);
        int lastTx = (int) Math.floorDiv((long) Math.floor(map.camX + halfW), tileWorld);
        int firstTz = (int) Math.floorDiv((long) Math.floor(map.camZ - halfH), tileWorld);
        int lastTz = (int) Math.floorDiv((long) Math.floor(map.camZ + halfH), tileWorld);
        com.mojang.blaze3d.systems.RenderSystem.enableBlend();
        for (int tz = firstTz; tz <= lastTz; tz++) {
            for (int tx = firstTx; tx <= lastTx; tx++) {
                int wx0 = tx * tileWorld;
                int wz0 = tz * tileWorld;
                net.minecraft.resources.ResourceLocation texture = Ap2MapCache.getOrRequest(wx0, wz0, step);
                if (texture != null) {
                    int px0 = sx(wx0);
                    int py0 = sy(wz0);
                    int px1 = sx(wx0 + tileWorld);
                    int py1 = sy(wz0 + tileWorld);
                    g.blit(texture, px0, py0, px1 - px0, py1 - py0, 0.0f, 0.0f, 128, 128, 128, 128);
                }
            }
        }
        com.mojang.blaze3d.systems.RenderSystem.disableBlend();

        double gridStep = gridStep();
        double startX = Math.floor((map.camX - halfW) / gridStep) * gridStep;
        double startZ = Math.floor((map.camZ - halfH) / gridStep) * gridStep;
        for (double wx = startX; sx(wx) < mapX1 + 40; wx += gridStep) {
            int x = sx(wx);
            g.fill(x, mapY0, x + 1, mapY1, wx % (gridStep * 4) == 0 ? 0x35FFFFFF : 0x14FFFFFF);
        }
        for (double wz = startZ; sy(wz) < mapY1 + 40; wz += gridStep) {
            int y = sy(wz);
            g.fill(mapX0, y, mapX1, y + 1, wz % (gridStep * 4) == 0 ? 0x35FFFFFF : 0x14FFFFFF);
        }

        if (runwayIn != null) {
            runwayStrip(g, sx(runwayIn.startX()), sy(runwayIn.startZ()), sx(runwayIn.endX()), sy(runwayIn.endZ()));
            g.fill(sx(runwayIn.startX()) - 2, sy(runwayIn.startZ()) - 2,
                    sx(runwayIn.startX()) + 3, sy(runwayIn.startZ()) + 3, 0xFF44FF44);
        }
        int point = -1;
        FlightInput.Waypoint prev = null;
        for (int i = 0; i < waypoints.size(); i++) {
            FlightInput.Waypoint wp = waypoints.get(i);
            if (!wp.isPoint()) {
                continue;
            }
            point++;
            int x = sx(wp.x());
            int y = sy(wp.z());
            if (prev != null) {
                dashedLine(g, sx(prev.x()), sy(prev.z()), x, y, 0xFF5599FF, 1);
            }
            prev = wp;
            int radiusPx = (int) Math.max(2, wp.radius() * map.scale);
            boolean bad = point < wpBad.length && wpBad[point];
            g.fill(x - radiusPx, y, x + radiusPx + 1, y + 1, bad ? 0x55FF4444 : 0x3355AAFF);
            g.fill(x, y - radiusPx, x + 1, y + radiusPx + 1, bad ? 0x55FF4444 : 0x3355AAFF);
            boolean active = mode == ApMode.AUTO && point == wpIndex;
            // red = this airframe cannot fly it
            int colour = bad ? 0xFFFF3333
                    : i == dragWp ? 0xFFFFFF33
                    : active ? 0xFF55FF55 : 0xFFFFAA00;
            g.fill(x - 3, y - 3, x + 4, y + 4, colour);
            g.drawString(font, String.valueOf(i + 1), x + 4, y - 4, 0xFFFFFFFF);
        }
        List<FlightInput.Waypoint> points = FlightInput.points(waypoints);
        if (!points.isEmpty() && !oneWay) {
            FlightInput.Waypoint last = points.get(points.size() - 1);
            if (endAction == FlightInput.END_CYCLE && points.size() > 1) {
                FlightInput.Waypoint first = points.get(0);
                dashedLine(g, sx(last.x()), sy(last.z()), sx(first.x()), sy(first.z()), 0x555599FF, 1);
            } else if (endAction == FlightInput.END_LOITER) {
                circleOutline(g, sx(last.x()), sy(last.z()),
                        (int) Math.max(3, loiterRadius * map.scale), 0x66FFAA00);
            } else if (endAction == FlightInput.END_RTL && runwayIn != null) {
                dashedLine(g, sx(last.x()), sy(last.z()), sx(runwayIn.startX()), sy(runwayIn.startZ()),
                        0x5544CC44, 1);
            }
        }
        if (messageBox != null && messageBox.field != null) {
            flyMark(g, flyX, flyZ);
        } else if (mode == ApMode.GUIDED && guidedTarget != null) {
            flyMark(g, guidedTarget.x(), guidedTarget.z());
        }
        if (hasShip || planeX != 0 || planeZ != 0) {
            pathLine(g, sx(liveX), sy(liveZ));
            MissionUi.plane(g, sx(liveX), sy(liveZ), liveYaw);
        }
        g.disableScissor();
    }

    private void pathLine(GuiGraphics g, int x, int y) {
        int first = pathStart();
        if (first < 0) {
            return;
        }
        double noseX = x + 0.5 + Math.sin(liveYaw) * MissionUi.PLANE_NOSE;
        double noseY = y + 0.5 - Math.cos(liveYaw) * MissionUi.PLANE_NOSE;
        g.drawManaged(() -> drawPath(g, noseX, noseY, first));
    }

    private int pathStart() {
        int start = -1;
        double closest = Double.MAX_VALUE;
        for (int i = 0; i < Math.min(path.length, PATH_SEARCH * 2); i += 2) {
            double d = Math.hypot(path[i] - liveX, path[i + 1] - liveZ);
            if (d < closest) {
                closest = d;
                start = i;
            }
        }
        double clear = MissionUi.PLANE_NOSE / map.scale;
        while (start >= 0 && start < path.length && Math.hypot(path[start] - liveX, path[start + 1] - liveZ) < clear) {
            start += 2;
        }
        return start < path.length ? start : -1;
    }

    private void drawPath(GuiGraphics g, double startX, double startY, int first) {
        double fromX = startX;
        double fromY = startY;
        double walked = 0.0;
        for (int i = first; i < path.length; i += 2) {
            double toX = (mapX0 + mapX1) / 2.0 + (path[i] - map.camX) * map.scale;
            double toY = (mapY0 + mapY1) / 2.0 + (path[i + 1] - map.camZ) * map.scale;
            double length = Math.hypot(toX - fromX, toY - fromY);
            for (double s = 0.0; s < length; s += 1.0) {
                if ((walked + s) % PATH_DASH < PATH_DASH_ON) {
                    int px = (int) Math.floor(fromX + (toX - fromX) * s / length);
                    int py = (int) Math.floor(fromY + (toY - fromY) * s / length);
                    g.fill(px, py, px + 1, py + 1, PATH_MARK);
                }
            }
            walked += length;
            fromX = toX;
            fromY = toY;
        }
    }

    private void flyMark(GuiGraphics g, double x, double z) {
        int px = sx(x);
        int py = sy(z);
        dashedLine(g, sx(liveX), sy(liveZ), px, py, FLY_MARK, 1);
        g.fill(px - 3, py - 3, px + 4, py + 4, FLY_MARK);
        g.drawString(font, "G", px + 4, py - 4, 0xFFFFFFFF);
    }

    private void renderPlan(GuiGraphics g) {
        recomputeReachability();
        renderMap(g);
        renderMapStrip(g);
        renderRouteInfo(g);
        g.fill(sideX, bodyY0, sideX + 1, bodyY1, MissionUi.CONTROL);
        int x0 = sideX + 5;
        int textY = (FIELD_H - 7) / 2;
        g.drawString(font, Lang.tr("gui.ap.plan.radius"), x0, sideRowY + textY, LABEL, false);
        g.drawString(font, Lang.tr("gui.ap.plan.new_alt"), x0, sideRowY + TABLE_ROW_H + textY, LABEL, false);
        int headerY = wpListY - 10;
        int header = 0xFF999999;
        g.drawString(font, "#", x0, headerY, header, false);
        g.drawString(font, Lang.tr("gui.ap.plan.col_cmd"), colCmdX + 3, headerY, header, false);
        g.drawString(font, "X", colXX + 4, headerY, header, false);
        g.drawString(font, "Z", colZX + 4, headerY, header, false);
        // right aligned so the wide IO label grows into the empty end of Z
        boolean ioColumn = getFocused() instanceof EditBox box && ioFields.contains(box);
        Component last = Lang.tr(ioColumn ? "gui.ap.plan.col_io" : "gui.ap.plan.col_alt");
        g.drawString(font, last, colAltX + colAltW - font.width(last), headerY, ioColumn ? MissionUi.GREEN : header, false);
        int active = activeRow();
        int visible = visibleWpRows();
        for (int i = 0; i < visible && wpScroll + i < waypoints.size(); i++) {
            int row = wpScroll + i;
            int y = wpListY + i * TABLE_ROW_H;
            g.drawString(font, String.valueOf(row + 1), x0, y + textY, row == active ? 0xFF55FF55 : LABEL, false);
            if (!waypoints.get(row).isPoint()) {
                g.fill(colXX, y, colXX + colCoordW, y + FIELD_H, 0xFF2E2F30);
                g.fill(colZX, y, colZX + colCoordW, y + FIELD_H, 0xFF2E2F30);
            }
        }
        drawScrollbar(g, tableX1 + 2, wpListY, wpListY + visible * TABLE_ROW_H - 2, wpScroll, visible, waypoints.size());
    }

    private int activeRow() {
        if (mode != ApMode.AUTO) {
            return -1;
        }
        int point = -1;
        for (int i = 0; i < waypoints.size(); i++) {
            if (waypoints.get(i).isPoint() && ++point == wpIndex) {
                return i;
            }
        }
        return -1;
    }

    private void renderRouteInfo(GuiGraphics g) {
        double length = 0.0;
        List<FlightInput.Waypoint> points = FlightInput.points(waypoints);
        for (int i = 1; i < points.size(); i++) {
            length += Math.hypot(points.get(i).x() - points.get(i - 1).x(), points.get(i).z() - points.get(i - 1).z());
        }
        boolean anyBad = false;
        for (boolean b : wpBad) {
            anyBad |= b;
        }
        Component info = Lang.tr("gui.ap.plan.info", points.size(), (int) length);
        int x = stripTextEnd + 14;
        int y = mapY1 + 1 + (STRIP_H - 1) / 2 - 3;
        g.drawString(font, info, x, y, LABEL, false);
        if (anyBad) {
            g.drawString(font, Lang.tr("gui.ap.plan.unreachable"), x + font.width(info) + 10, y, 0xFFFF6666, false);
        }
    }

    private void runwayStrip(GuiGraphics g, int x0, int y0, int x1, int y1) {
        int len = (int) Math.max(1, Math.hypot(x1 - x0, y1 - y0));
        g.drawManaged(() -> {
            for (int i = 0; i <= len; i++) {
                int x = x0 + (x1 - x0) * i / len;
                int y = y0 + (y1 - y0) * i / len;
                if (x >= mapX0 - 1 && x <= mapX1 && y >= mapY0 - 1 && y <= mapY1) {
                    g.fill(x - 1, y - 1, x + 2, y + 2, 0xFF1C1D1E);
                }
            }
            for (int i = 0; i <= len; i++) {
                int x = x0 + (x1 - x0) * i / len;
                int y = y0 + (y1 - y0) * i / len;
                if (i / 3 % 2 == 0 && x >= mapX0 && x < mapX1 && y >= mapY0 && y < mapY1) {
                    g.fill(x, y, x + 1, y + 1, MissionUi.TEXT);
                }
            }
        });
    }

    private void dashedLine(GuiGraphics g, int x0, int y0, int x1, int y1, int color, int thickness) {
        double len = Math.max(1, Math.hypot(x1 - x0, y1 - y0));
        int steps = (int) (len / 4);
        for (int i = 0; i <= steps; i++) {
            if ((i & 1) == 0) {
                int x = x0 + (int) ((x1 - x0) * i / (double) Math.max(1, steps));
                int y = y0 + (int) ((y1 - y0) * i / (double) Math.max(1, steps));
                g.fill(x, y, x + thickness, y + thickness, color);
            }
        }
    }

   // loiter circle preview on plan map
    private void circleOutline(GuiGraphics g, int cx, int cy, int radius, int color) {
        int steps = Math.max(24, Math.min(180, radius));
        for (int i = 0; i < steps; i++) {
            double a = i * 2.0 * Math.PI / steps;
            int px = cx + (int) Math.round(Math.cos(a) * radius);
            int py = cy + (int) Math.round(Math.sin(a) * radius);
            if (px >= mapX0 && px < mapX1 - 1 && py >= mapY0 && py < mapY1 - 1) {
                g.fill(px, py, px + 1, py + 1, color);
            }
        }
    }

    // PARAMS tab

    private void layoutTree(int bottom, List<ParamRow> rows) {
        treeX0 = bodyX0 + 5;
        treeY0 = bodyY0 + 5;
        treeX1 = bodyX1 - 8;
        treeY1 = bottom;
        int nameW = 0;
        for (ParamRow row : rows) {
            row.controls.clear();
            if (row.kind != PARAM_SECTION) {
                nameW = Math.max(nameW, font.width(row.label));
            }
        }
        treeCtrlX = treeX0 + TREE_NAME_X + nameW + 12;
    }

    private void initParams() {
        paramStripY = bodyY1 - 1 - PARAM_STRIP_H;
        layoutTree(paramStripY - 2, paramRows);
        clampParamScroll();
        List<ParamRow> rows = treeRows(paramRows);
        int visible = visibleTreeRows();
        for (int i = 0; i < visible && paramScroll + i < rows.size(); i++) {
            ParamRow row = rows.get(paramScroll + i);
            int y = treeY0 + i * TABLE_ROW_H;
            AbstractWidget control = switch (row.kind) {
                case 0 -> paramField(row, y);
                case 1 -> new ParamToggle(y, "gui.ap.one_way.on", "gui.ap.one_way.off",
                        () -> oneWay, () -> oneWay = !oneWay);
                case 3 -> new ParamToggle(y, "gui.ap.reattack.on", "gui.ap.reattack.off",
                        () -> allowReattack, () -> allowReattack = !allowReattack);
                case 7 -> new ParamToggle(y, "gui.ap.go_around.on", "gui.ap.go_around.off",
                        () -> allowGoAround, () -> allowGoAround = !allowGoAround);
                case 5 -> new ParamToggle(y, "gui.ap.keep_loaded.on", "gui.ap.keep_loaded.off",
                        () -> keepLoaded, () -> keepLoaded = !keepLoaded);
                case 4 -> paramDrop(y, endActionLabels, () -> endAction, picked -> endAction = picked);
                case 6 -> paramDrop(y, gyroModeLabels, () -> gyroMode, picked -> gyroMode = picked);
                default -> new SectionRow(row, y);
            };
            row.controls.add(addRenderableWidget(control));
        }
        initParamBar();
    }

    private List<ParamRow> treeRows(List<ParamRow> all) {
        List<ParamRow> rows = new ArrayList<>(all.size());
        for (ParamRow row : all) {
            if (row.kind == PARAM_SECTION || openSections.contains(row.section)) {
                rows.add(row);
            }
        }
        return rows;
    }

    private EditBox paramField(ParamRow row, int y) {
        EditBox box = numberField(treeCtrlX, y, PARAM_CTRL_W, row.value);
        box.setResponder(s -> {
            row.value = s;
            paramsDirty = true;
        });
        return box;
    }

    private DropBox paramDrop(int y, List<Component> options, java.util.function.IntSupplier current,
            java.util.function.IntConsumer pick) {
        return new DropBox(treeCtrlX, y, PARAM_CTRL_W, options, current, picked -> {
            pick.accept(picked);
            paramsDirty = true;
        });
    }

    private final class TickBox extends AbstractButton {

        private final java.util.function.BooleanSupplier on;
        private final Runnable flip;

        TickBox(int x, int y, Component label, java.util.function.BooleanSupplier on, Runnable flip) {
            super(x, y, TREE_BOX + 4 + font.width(label), FIELD_H, label);
            this.on = on;
            this.flip = flip;
        }

        @Override
        public void onPress() {
            flip.run();
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            int x = getX();
            int y = getY() + (height - TREE_BOX) / 2;
            g.fill(x, y, x + TREE_BOX, y + TREE_BOX, isHovered() ? MissionUi.GREEN : TREE_LINE);
            g.fill(x + 1, y + 1, x + TREE_BOX - 1, y + TREE_BOX - 1, MissionUi.FIELD);
            if (on.getAsBoolean()) {
                g.fill(x + 2, y + 4, x + 3, y + 6, MissionUi.GREEN);
                g.fill(x + 3, y + 5, x + 4, y + 7, MissionUi.GREEN);
                g.fill(x + 4, y + 4, x + 5, y + 6, MissionUi.GREEN);
                g.fill(x + 5, y + 3, x + 6, y + 5, MissionUi.GREEN);
                g.fill(x + 6, y + 2, x + 7, y + 4, MissionUi.GREEN);
            }
            g.drawString(font, getMessage(), x + TREE_BOX + 4, getY() + (height - 7) / 2, MissionUi.TEXT, false);
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            defaultButtonNarrationText(output);
        }
    }

    private final class ParamToggle extends AbstractButton {

        private final String onLabel;
        private final String offLabel;
        private final java.util.function.BooleanSupplier on;
        private final Runnable flip;

        ParamToggle(int y, String onLabel, String offLabel, java.util.function.BooleanSupplier on, Runnable flip) {
            super(treeCtrlX, y, PARAM_CTRL_W, FIELD_H, Component.empty());
            this.onLabel = onLabel;
            this.offLabel = offLabel;
            this.on = on;
            this.flip = flip;
        }

        @Override
        public void onPress() {
            flip.run();
            paramsDirty = true;
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            boolean state = on.getAsBoolean();
            MissionUi.button(g, font, getX(), getY(), width, height, Lang.tr(state ? onLabel : offLabel),
                    isHovered() ? MissionUi.BUTTON_HOVER : state ? MissionUi.BUTTON_READY : MissionUi.BUTTON_BLOCKED);
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            defaultButtonNarrationText(output);
        }
    }

    private final class SectionRow extends AbstractButton {

        private final String section;

        SectionRow(ParamRow row, int y) {
            super(treeX0, y, TREE_BOX + 4 + font.width(row.label), FIELD_H, row.label);
            section = row.section;
        }

        @Override
        public void onPress() {
            if (!openSections.remove(section)) {
                openSections.add(section);
            }
            rebuild();
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            int x = getX();
            int y = getY() + (height - TREE_BOX) / 2;
            int mark = isHovered() ? MissionUi.GREEN : MissionUi.TEXT;
            g.fill(x, y, x + TREE_BOX, y + TREE_BOX, isHovered() ? MissionUi.GREEN : TREE_LINE);
            g.fill(x + 1, y + 1, x + TREE_BOX - 1, y + TREE_BOX - 1, MissionUi.FIELD);
            g.fill(x + 2, y + 4, x + 7, y + 5, mark);
            if (!openSections.contains(section)) {
                g.fill(x + 4, y + 2, x + 5, y + 7, mark);
            }
            g.drawString(font, getMessage(), x + TREE_BOX + 4, getY() + (height - 7) / 2, mark, false);
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            defaultButtonNarrationText(output);
        }
    }

    private int buttonWidth(Component label) {
        return Math.max(48, font.width(label) + 16);
    }

    private void initParamBar() {
        Component save = Lang.tr("gui.ap.save_params");
        Component reset = Lang.tr("gui.ap.reset_tune");
        Component export = Lang.tr("gui.ap.export");
        Component load = Lang.tr("gui.ap.import");
        int gap = 3;
        int y = paramStripY + 3;
        int saveW = buttonWidth(save);
        addRenderableWidget(new MissionButton(treeX0, y, saveW, BOX_BUTTON_H, save, () -> {
            harvestParams();
            sendParams();
            paramsDirty = false;
        }));
        addRenderableWidget(new MissionButton(treeX0 + saveW + gap, y, buttonWidth(reset), BOX_BUTTON_H, reset, () ->
                PacketDistributor.sendToServer(new Autopilot2Networking.ActionPayload(pos,
                        Autopilot2Networking.ActionPayload.RESET_TUNE, ""))));
        int importX = bodyX1 - 5 - buttonWidth(load);
        int exportX = importX - gap - buttonWidth(export);
        fileNameBox = new MissionField(exportX - gap - 110, y + 1, 110);
        fileNameBox.setValue(pFileName);
        addRenderableWidget(fileNameBox);
        addRenderableWidget(new MissionButton(exportX, y, buttonWidth(export), BOX_BUTTON_H, export, () -> {
            pushDirty();
            PacketDistributor.sendToServer(new Autopilot2Networking.ActionPayload(pos,
                    Autopilot2Networking.ActionPayload.EXPORT, ""));
        }));
        addRenderableWidget(new MissionButton(importX, y, buttonWidth(load), BOX_BUTTON_H, load, () -> {
            String text = Ap2ClientHooks.readImportFile(exportFileName());
            if (text != null) {
                PacketDistributor.sendToServer(new Autopilot2Networking.ActionPayload(pos,
                        Autopilot2Networking.ActionPayload.IMPORT, text));
                routeDirty = false;
                paramsDirty = false;
            }
        }));
    }

    private int visibleTreeRows() {
        return Math.max(1, (treeY1 - treeY0) / TABLE_ROW_H);
    }

    private void clampParamScroll() {
        paramScroll = Mth.clamp(paramScroll, 0, Math.max(0, treeRows(paramRows).size() - visibleTreeRows()));
    }

    private boolean rowInUse(ParamRow row) {
        for (AbstractWidget control : row.controls) {
            boolean used = control instanceof EditBox ? control.isFocused()
                    : control instanceof DropBox ? dropMenu != null && dropMenu.box == control
                    : control.isHovered() && control.isActive();
            if (used) {
                return true;
            }
        }
        return false;
    }

    private void renderParams(GuiGraphics g) {
        renderTree(g, treeRows(paramRows), paramScroll);
        g.fill(bodyX0 + 1, paramStripY, bodyX1 - 1, bodyY1 - 1, MissionUi.FIELD);
        g.fill(bodyX0 + 1, paramStripY, bodyX1 - 1, paramStripY + 1, MissionUi.CONTROL);
    }

    private void renderTree(GuiGraphics g, List<ParamRow> rows, int scroll) {
        int visible = visibleTreeRows();
        int stem = treeX0 + TREE_BOX / 2;
        int textY = (FIELD_H - 7) / 2;
        g.drawManaged(() -> {
            for (int i = 0; i < visible && scroll + i < rows.size(); i++) {
                int index = scroll + i;
                ParamRow row = rows.get(index);
                int y = treeY0 + i * TABLE_ROW_H;
                if (row.kind == PARAM_SECTION) {
                    if (openSections.contains(row.section)) {
                        dots(g, stem, y + (FIELD_H + TREE_BOX) / 2, stem + 1, y + TABLE_ROW_H);
                    }
                    continue;
                }
                boolean last = index + 1 == rows.size() || rows.get(index + 1).kind == PARAM_SECTION;
                int branchY = y + FIELD_H / 2;
                dots(g, stem, y, stem + 1, last ? branchY + 1 : y + TABLE_ROW_H);
                dots(g, stem + 1, branchY, treeX0 + TREE_NAME_X - 3, branchY + 1);
                int color = rowInUse(row) ? MissionUi.GREEN
                        : row.dead != null && row.dead.getAsBoolean() ? TREE_DEAD : LABEL;
                g.drawString(font, row.label, treeX0 + TREE_NAME_X, y + textY, color, false);
            }
        });
        drawScrollbar(g, treeX1 + 1, treeY0, treeY1, scroll, visible, rows.size());
    }

    private void dots(GuiGraphics g, int x0, int y0, int x1, int y1) {
        for (int y = y0; y < y1; y++) {
            for (int x = x0; x < x1; x++) {
                if ((x + y & 1) == 0) {
                    g.fill(x, y, x + 1, y + 1, TREE_LINE);
                }
            }
        }
    }

    // IO tab

    private void initIo() {
        buildIoTree();
        layoutTree(bodyY1 - 3, ioTree);
        List<ParamRow> rows = treeRows(ioTree);
        ioScroll = Mth.clamp(ioScroll, 0, Math.max(0, rows.size() - visibleTreeRows()));
        int visible = visibleTreeRows();
        for (int i = 0; i < visible && ioScroll + i < rows.size(); i++) {
            ParamRow row = rows.get(ioScroll + i);
            int y = treeY0 + i * TABLE_ROW_H;
            if (row.kind == PARAM_SECTION) {
                row.controls.add(addRenderableWidget(new SectionRow(row, y)));
            } else if (row.place != null) {
                row.place.accept(y);
            }
        }
    }

    private void buildIoTree() {
        ioTree.clear();
        ioTree.add(new ParamRow(Lang.tr("gui.ap.io.servos"), PARAM_SECTION, "servos", null));
        for (Autopilot2Networking.ServoRow servo : sortedServoRows()) {
            int index = servo.index();
            ParamRow row = new ParamRow(Lang.tr("gui.ap.io.servo", index), 0, "servos", null);
            row.dead = () -> findServo(index) == null || !findServo(index).live();
            row.place = y -> servoControls(row, index, y);
            ioTree.add(row);
        }
        if (servoRows.isEmpty()) {
            ioTree.add(new ParamRow(Lang.tr("gui.ap.io.none"), 0, "servos", null));
        }
        ioTree.add(new ParamRow(Lang.tr("gui.ap.io.inputs_outputs"), PARAM_SECTION, "io", null));
        for (Autopilot2Networking.IoRow io : sortedIoRows()) {
            int index = io.index();
            ParamRow row = new ParamRow(Lang.tr("gui.ap.io.block", index), 0, "io", null);
            row.dead = () -> findIo(index) == null || !findIo(index).live();
            row.place = y -> ioControls(row, io, y);
            ioTree.add(row);
        }
        if (ioRows.isEmpty()) {
            ioTree.add(new ParamRow(Lang.tr("gui.ap.io.none"), 0, "io", null));
        }
    }

    private void orphanCross(ParamRow row, int y, Runnable remove) {
        RowButton cross = new RowButton(treeCtrlX + IO_WIDE + 4 + IO_WIDE + 4 + IO_NARROW + 4, y, FIELD_H,
                RowButton.DELETE, remove);
        cross.shownWhile = row.dead;
        row.controls.add(addRenderableWidget(cross));
    }

    private void servoControls(ParamRow row, int index, int y) {
        row.controls.add(addRenderableWidget(new DropBox(treeCtrlX, y, IO_WIDE, axisLabels,
                () -> AXES.indexOf(servoAxis(index)), picked -> sendServo(index, AXES.get(picked), servoReversed(index)))));
        row.controls.add(addRenderableWidget(new TickBox(treeCtrlX + IO_WIDE + 4, y, Lang.tr("gui.ap.io.reverse"),
                () -> servoReversed(index), () -> sendServo(index, servoAxis(index), !servoReversed(index)))));
        orphanCross(row, y, () -> PacketDistributor.sendToServer(
                new Autopilot2Networking.SetServoPayload(pos, index, 0, false, true)));
    }

    private void ioControls(ParamRow row, Autopilot2Networking.IoRow io, int y) {
        int index = io.index();
        int x = treeCtrlX;
        row.controls.add(addRenderableWidget(new MissionButton(x, y, IO_WIDE, FIELD_H,
                Lang.tr(io.isOutput() ? "gui.ap.io.out" : "gui.ap.io.in"), () -> {
                    Autopilot2Networking.IoRow cur = findIo(index);
                    if (cur != null) {
                        sendIo(index, !cur.isOutput(), 0);
                    }
                })));
        x += IO_WIDE + 4;
        row.controls.add(addRenderableWidget(new DropBox(x, y, IO_WIDE, io.isOutput() ? outputLabels : inputLabels,
                () -> ioType(index), picked -> pickIoType(index, picked))));
        x += IO_WIDE + 4;
        if (io.isOutput() && io.function() == Autopilot2BlockEntity.IO_OUT_KEY) {
            row.controls.add(addRenderableWidget(new KeyField(x, y, index)));
        } else if (io.isOutput() && io.function() != Autopilot2BlockEntity.IO_OUT_DROP) {
            boolean pitch = io.function() == Autopilot2BlockEntity.IO_OUT_GYRO_PITCH;
            row.controls.add(addRenderableWidget(new MissionButton(x, y, IO_NARROW, FIELD_H,
                    (pitch ? ControlChannel.PITCH : ControlChannel.ROLL).label(), () -> flipGyroAxis(index))));
        } else if (!io.isOutput() && io.function() == Autopilot2BlockEntity.IO_IN_MODE) {
            row.controls.add(addRenderableWidget(new DropBox(x, y, IO_NARROW, modeLabels, () -> inputMode(index),
                    picked -> sendIo(index, false, Autopilot2BlockEntity.IO_IN_MODE, INPUT_MODES.get(picked).ordinal()))));
        }
        orphanCross(row, y, () -> PacketDistributor.sendToServer(
                new Autopilot2Networking.SetIoPayload(pos, index, false, 0, 0, true)));
    }

    private int inputMode(int index) {
        Autopilot2Networking.IoRow row = findIo(index);
        return row != null ? Math.max(0, INPUT_MODES.indexOf(ApMode.byOrdinal(row.argument()))) : 0;
    }

    private final class KeyField extends AbstractButton {

        private final int index;

        KeyField(int x, int y, int index) {
            super(x, y, IO_NARROW, FIELD_H, Component.empty());
            this.index = index;
        }

        @Override
        public void onPress() {
            keyTarget = index;
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            boolean armed = keyTarget == index;
            Autopilot2Networking.IoRow row = findIo(index);
            int key = row != null ? row.argument() : TerminalKeys.NONE;
            Component text = armed ? Component.literal("...")
                    : key == TerminalKeys.NONE ? Lang.tr("gui.ap.io.key.none")
                    : InputConstants.Type.KEYSYM.getOrCreate(key).getDisplayName();
            MissionUi.field(g, getX(), getY(), width, height, armed, isHovered());
            g.drawString(font, fit(text, width - 6), getX() + 3, getY() + (height - 7) / 2, MissionUi.TEXT, false);
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            defaultButtonNarrationText(output);
        }
    }

    private int ioType(int index) {
        Autopilot2Networking.IoRow row = findIo(index);
        if (row == null) {
            return 0;
        }
        if (!row.isOutput()) {
            return Mth.clamp(row.function(), 0, 1);
        }
        return switch (row.function()) {
            case Autopilot2BlockEntity.IO_OUT_DROP -> 0;
            case Autopilot2BlockEntity.IO_OUT_KEY -> 2;
            default -> 1;
        };
    }

    private void pickIoType(int index, int picked) {
        Autopilot2Networking.IoRow row = findIo(index);
        if (row == null) {
            return;
        }
        if (!row.isOutput()) {
            sendIo(index, false, picked, picked == Autopilot2BlockEntity.IO_IN_MODE ? ApMode.AUTO.ordinal() : 0);
        } else if (picked == 0) {
            sendIo(index, true, Autopilot2BlockEntity.IO_OUT_DROP);
        } else if (picked == 2) {
            sendIo(index, true, Autopilot2BlockEntity.IO_OUT_KEY);
        } else if (ioType(index) != 1) {
            sendIo(index, true, Autopilot2BlockEntity.IO_OUT_GYRO_ROLL);
        }
    }

    private void flipGyroAxis(int index) {
        Autopilot2Networking.IoRow row = findIo(index);
        if (row != null) {
            sendIo(index, true, row.function() == Autopilot2BlockEntity.IO_OUT_GYRO_ROLL
                    ? Autopilot2BlockEntity.IO_OUT_GYRO_PITCH : Autopilot2BlockEntity.IO_OUT_GYRO_ROLL);
        }
    }

    private void sendIo(int index, boolean isOutput, int function) {
        sendIo(index, isOutput, function, 0);
    }

    private void sendIo(int index, boolean isOutput, int function, int argument) {
        PacketDistributor.sendToServer(new Autopilot2Networking.SetIoPayload(pos, index, isOutput, function, argument, false));
    }

    private void sendServo(int index, int channel, boolean reversed) {
        PacketDistributor.sendToServer(new Autopilot2Networking.SetServoPayload(pos, index, channel, reversed, false));
    }

    private List<Autopilot2Networking.IoRow> sortedIoRows() {
        List<Autopilot2Networking.IoRow> sorted = new ArrayList<>(ioRows);
        sorted.sort((a, b) -> a.live() == b.live() ? Integer.compare(a.index(), b.index())
                : (a.live() ? -1 : 1));
        return sorted;
    }

    private List<Autopilot2Networking.ServoRow> sortedServoRows() {
        List<Autopilot2Networking.ServoRow> sorted = new ArrayList<>(servoRows);
        sorted.sort((a, b) -> a.live() == b.live() ? Integer.compare(a.index(), b.index())
                : (a.live() ? -1 : 1));
        return sorted;
    }

    private Autopilot2Networking.ServoRow findServo(int index) {
        for (Autopilot2Networking.ServoRow row : servoRows) {
            if (row.index() == index) {
                return row;
            }
        }
        return null;
    }

    private int servoAxis(int index) {
        Autopilot2Networking.ServoRow row = findServo(index);
        return row != null ? row.channel() : ControlChannel.ROLL.ordinal();
    }

    private boolean servoReversed(int index) {
        Autopilot2Networking.ServoRow row = findServo(index);
        return row != null && row.reversed();
    }

    private Autopilot2Networking.IoRow findIo(int index) {
        for (Autopilot2Networking.IoRow row : ioRows) {
            if (row.index() == index) {
                return row;
            }
        }
        return null;
    }

    private String ioSignature() {
        StringBuilder sb = new StringBuilder();
        for (Autopilot2Networking.IoRow row : ioRows) {
            sb.append(row.index()).append(row.isOutput() ? 'o' : 'i').append(row.function()).append(':')
                    .append(row.argument()).append(';');
        }
        for (Autopilot2Networking.ServoRow row : servoRows) {
            sb.append(row.index()).append('s').append(row.channel()).append(row.reversed() ? 'r' : 'n').append(';');
        }
        return sb.toString();
    }

    private void renderIo(GuiGraphics g) {
        renderTree(g, treeRows(ioTree), ioScroll);
    }

    // input

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        mouseX = canvasX(mouseX);
        mouseY = canvasY(mouseY);
        keyTarget = -1;
        if (messageBox != null) {
            messageBox.mouseClicked(mouseX, mouseY, button);
            return true;
        }
        if (dropMenu != null) {
            dropMenu.mouseClicked(mouseX, mouseY);
            dropMenu = null;
            return true;
        }
        if (overMap(mouseX, mouseY)) {
            if (button == 1) {
                dragging = true;
                dragLastX = mouseX;
                dragLastY = mouseY;
                return true;
            }
            if (button == 0) {
                double wx = map.camX + (mouseX - (mapX0 + mapX1) / 2.0) / map.scale;
                double wz = map.camZ + (mouseY - (mapY0 + mapY1) / 2.0) / map.scale;
                if (tab == TAB_DATA) {
                    askFlyTo(wx, wz);
                    return true;
                }
                int hit = waypointAt(mouseX, mouseY);
                if (hit >= 0) {
                    dragWp = hit; // grabbing point moves it not adding new one
                    return true;
                }
                addWaypoint(wx, wz);
                return true;
            }
        }
        boolean used = super.mouseClicked(mouseX, mouseY, button);
        if (!used && tab == TAB_PARAMS) {
            setFocused(null);
        }
        return used;
    }

    private boolean overMap(double mouseX, double mouseY) {
        return (tab == TAB_PLAN || tab == TAB_DATA)
                && mouseX >= mapX0 && mouseX < mapX1 && mouseY >= mapY0 && mouseY < mapY1;
    }

    private int waypointAt(double mouseX, double mouseY) {
        int best = -1;
        double bestD = 7.0;                    // pixels
        for (int i = 0; i < waypoints.size(); i++) {
            FlightInput.Waypoint wp = waypoints.get(i);
            double d = Math.hypot(sx(wp.x()) - mouseX, sy(wp.z()) - mouseY);
            if (wp.isPoint() && d <= bestD) {
                bestD = d;
                best = i;
            }
        }
        return best;
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        Window window = minecraft.getWindow();
        dragX = dragX * window.getWidth() / window.getGuiScaledWidth() / pixelScale;
        dragY = dragY * window.getHeight() / window.getGuiScaledHeight() / pixelScale;
        mouseX = canvasX(mouseX);
        mouseY = canvasY(mouseY);
        if (messageBox != null) {
            return true;
        }
        if (dragWp >= 0 && button == 0) {
            if (dragWp < waypoints.size()) {
                double wx = map.camX + (mouseX - (mapX0 + mapX1) / 2.0) / map.scale;
                double wz = map.camZ + (mouseY - (mapY0 + mapY1) / 2.0) / map.scale;
                FlightInput.Waypoint old = waypoints.get(dragWp);
                waypoints.set(dragWp, new FlightInput.Waypoint(Math.floor(wx), old.y(),
                        Math.floor(wz), old.radius()));
                routeChanged();
            }
            return true;
        }
        if (dragging && button == 1) {
            if (tab == TAB_DATA) {
                follow = false;
            }
            map.camX -= (mouseX - dragLastX) / map.scale;
            map.camZ -= (mouseY - dragLastY) / map.scale;
            dragLastX = mouseX;
            dragLastY = mouseY;
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        mouseX = canvasX(mouseX);
        mouseY = canvasY(mouseY);
        if (button == 0 && dragWp >= 0) {
            dragWp = -1;
            pushDirty(); // the route goes to the block only once on release
            rebuild(); // now the coordinate rows catch up
            return true;
        }
        if (button == 1) {
            dragging = false;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        mouseX = canvasX(mouseX);
        mouseY = canvasY(mouseY);
        if (messageBox != null) {
            return true;
        }
        dropMenu = null;
        if (overMap(mouseX, mouseY) || tab != TAB_PARAMS && tab != TAB_IO && mouseX >= mapX0 && mouseX < mapX1
                && mouseY >= mapY1 && mouseY < bodyY1) {
            double factor = scrollY > 0 ? 1.3 : 1.0 / 1.3;
            double wx = map.camX + (mouseX - (mapX0 + mapX1) / 2.0) / map.scale;
            double wz = map.camZ + (mouseY - (mapY0 + mapY1) / 2.0) / map.scale;
            map.scale = Mth.clamp(map.scale * factor, MAP_MIN_SCALE, MAP_MAX_SCALE);
            map.camX = wx - (mouseX - (mapX0 + mapX1) / 2.0) / map.scale;
            map.camZ = wz - (mouseY - (mapY0 + mapY1) / 2.0) / map.scale;
            return true;
        }
        if (tab == TAB_PLAN && mouseX >= sideX && mouseX < bodyX1 && mouseY >= wpListY && mouseY < tableBottom) {
            int old = wpScroll;
            wpScroll = Mth.clamp(wpScroll + (scrollY > 0 ? -1 : 1), 0, Math.max(0, waypoints.size() - visibleWpRows()));
            if (wpScroll != old) {
                rebuild();
            }
            return true;
        }
        if (tab == TAB_DATA && dataPanel == PANEL_LOG && mouseX >= bodyX0 && mouseX < dataSplitX
                && mouseY >= panelY0 && mouseY < bodyY1) {
            logScroll = Mth.clamp(logScroll + (scrollY > 0 ? 1 : -1), 0,
                    Math.max(0, logRows().size() - visibleLogRows()));
            return true;
        }
        if (tab == TAB_PARAMS && mouseX >= bodyX0 && mouseX < bodyX1 && mouseY >= bodyY0 && mouseY < paramStripY) {
            int old = paramScroll;
            paramScroll += scrollY > 0 ? -2 : 2;
            clampParamScroll();
            if (paramScroll != old) {
                rebuild();
            }
            return true;
        }
        if (tab == TAB_IO && mouseX >= bodyX0 && mouseX < bodyX1 && mouseY >= bodyY0 && mouseY < bodyY1) {
            int old = ioScroll;
            ioScroll = Mth.clamp(ioScroll + (scrollY > 0 ? -2 : 2), 0,
                    Math.max(0, treeRows(ioTree).size() - visibleTreeRows()));
            if (ioScroll != old) {
                rebuild();
            }
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyTarget >= 0) {
            // any key at all the terminal's own included so a key both have does both
            if (keyCode != GLFW.GLFW_KEY_ESCAPE && keyCode != GLFW.GLFW_KEY_UNKNOWN) {
                sendIo(keyTarget, true, Autopilot2BlockEntity.IO_OUT_KEY, keyCode);
            }
            keyTarget = -1;
            return true;
        }
        if (messageBox != null) {
            messageBox.keyPressed(keyCode, scanCode, modifiers);
            return true;
        }
        if (dropMenu != null && keyCode == GLFW.GLFW_KEY_ESCAPE) {
            dropMenu = null;
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean charTyped(char codePoint, int modifiers) {
        if (messageBox != null) {
            messageBox.charTyped(codePoint, modifiers);
            return true;
        }
        return super.charTyped(codePoint, modifiers);
    }

    private void sendParams() {
        PacketDistributor.sendToServer(new Autopilot2Networking.SaveParamsPayload(pos, runwayIn,
                maxPitch, maxRoll, maxYaw, cruiseSet, approachDist, takeoffClimb, dropRadius,
                oneWay, groundClearance, allowReattack, reattackDist,
                attackSpeed, diveAngleDeg, endAction, loiterRadius, keepLoaded,
                gyroMode, gyroRollStatic, gyroPitchStatic, stabClimbFactor, tuneAlt,
                new double[] {fbwaRoll, fbwaPitchUp, fbwaPitchDown}, gains.clone(), allowGoAround));
    }

    private static Double parse(String s) {
        try {
            return s == null || s.isEmpty() || s.equals("-") ? null : Double.parseDouble(s.replace(',', '.'));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static double orDefault(Double v, double def) {
        return v == null ? def : v;
    }

    private static String fmt(double v) {
        return v == Math.floor(v) ? String.valueOf((long) v) : String.format("%.1f", v);
    }

    private static String fmtG(double v) {
        return String.format("%.3f", v).replaceAll("0+$", "").replaceAll("\\.$", "");
    }

    @Override
    public void tick() {
        if (routeDirty && dragWp < 0 && ++routeIdle >= ROUTE_SAVE_TICKS) {
            pushRoute();
        }
        if (++refreshTimer >= 10) {
            refreshTimer = 0;
            PacketDistributor.sendToServer(new Autopilot2Networking.ActionPayload(pos,
                    Autopilot2Networking.ActionPayload.REFRESH, ""));
            if (tab == TAB_PLAN || tab == TAB_DATA) {
                prefetchOverview();
            }
        }
    }

    private void prefetchOverview() {
        int tileWorld = Ap2MapCache.tileWorldSize(8);
        int r = 1800;
        for (int wz = (int) map.camZ - r; wz <= map.camZ + r; wz += tileWorld) {
            for (int wx = (int) map.camX - r; wx <= map.camX + r; wx += tileWorld) {
                Ap2MapCache.getOrRequest(Math.floorDiv(wx, tileWorld) * tileWorld,
                        Math.floorDiv(wz, tileWorld) * tileWorld, 8);
            }
        }
        int closeTile = Ap2MapCache.tileWorldSize(1);
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                Ap2MapCache.getOrRequest(
                        (int) (Math.floorDiv((int) planeX, closeTile) + dx) * closeTile,
                        (int) (Math.floorDiv((int) planeZ, closeTile) + dz) * closeTile, 1);
            }
        }
    }

    @Override
    protected void renderCanvas(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        boolean covered = messageBox != null || dropMenu != null;
        renderScreen(graphics, covered ? -1 : mouseX, covered ? -1 : mouseY, partialTick);
        graphics.pose().pushPose();
        graphics.pose().translate(0.0F, 0.0F, 10.0F);
        if (dropMenu != null) {
            dropMenu.render(graphics, mouseX, mouseY);
        }
        if (messageBox != null) {
            messageBox.render(graphics, mouseX, mouseY, partialTick);
        } else if (hint != null) {
            graphics.renderTooltip(font, font.split(hint, 170), mouseX, mouseY);
        }
        graphics.pose().popPose();
        hint = null;
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        updateLive(partialTick);
        graphics.fill(winX0, winY0, winX1, winY1, MissionUi.BACKGROUND);
        drawFrame(graphics, winX0 - 1, winY0 - 1, winX1 + 1, winY1 + 1, 0xFF000000);
        drawFrame(graphics, winX0, winY0, winX1, winY1, MissionUi.CONTROL);
        renderHeader(graphics);
        switch (tab) {
            case TAB_DATA -> renderData(graphics);
            case TAB_PLAN -> renderPlan(graphics);
            case TAB_PARAMS -> renderParams(graphics);
            default -> renderIo(graphics);
        }
        drawFrame(graphics, bodyX0, bodyY0, bodyX1, bodyY1, MissionUi.CONTROL);
    }

    private void updateLive(float frameTicks) {
        double ease = liveReady ? 1.0 - Math.exp(-frameTicks / 3.0) : 1.0;
        liveReady = true;
        liveSpeed += (speed - liveSpeed) * ease;
        CraftPose pose = CraftPose.of(minecraft, pos, minecraft.getTimer().getGameTimeDeltaPartialTick(false));
        if (pose != null) {
            liveRoll = pose.roll();
            livePitch = pose.pitch();
            liveYaw = pose.yaw();
            liveX = pose.x();
            liveZ = pose.z();
            liveAlt = pose.y();
            return;
        }
        liveRoll = easeAngle(liveRoll, roll, ease);
        livePitch = easeAngle(livePitch, pitch, ease);
        liveYaw = easeAngle(liveYaw, planeYaw, ease);
        liveX += (planeX - liveX) * ease;
        liveZ += (planeZ - liveZ) * ease;
        liveAlt += (alt - liveAlt) * ease;
    }

    // NaN without ship physics the picture settles level and north
    private static double easeAngle(double from, double target, double ease) {
        double to = Double.isNaN(target) ? 0.0 : target;
        return from + Math.toRadians(Mth.wrapDegrees(Math.toDegrees(to - from))) * ease;
    }

    @Override
    protected void repositionElements() {
        rebuild();
    }
}
