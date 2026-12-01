package com.createardunautics.autopilot;

import com.createardunautics.CreateArdunautics;
import com.createardunautics.core.Lang;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

/**
 * Command ardunautics telemetry that switches the flight recorder for op level 2
 */
@EventBusSubscriber(modid = CreateArdunautics.MODID)
public final class TelemetryCommands {

    private TelemetryCommands() {
    }

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(
                Commands.literal("ardunautics")
                        .then(Commands.literal("telemetry")
                                .requires(source -> source.hasPermission(2))
                                .executes(ctx -> telemetryStatus(ctx.getSource()))
                                .then(Commands.literal("on")
                                        .executes(ctx -> telemetrySet(ctx.getSource(), true)))
                                .then(Commands.literal("off")
                                        .executes(ctx -> telemetrySet(ctx.getSource(), false)))
                                .then(Commands.literal("every")
                                        .then(Commands.argument("ticks", IntegerArgumentType.integer(1, 200))
                                                .executes(ctx -> telemetryEvery(ctx.getSource(),
                                                        IntegerArgumentType.getInteger(ctx, "ticks")))))));
    }

    private static int telemetryStatus(CommandSourceStack source) {
        source.sendSuccess(() -> Lang.tr("command.telemetry.status", FlightTelemetry.status()), false);
        return Command.SINGLE_SUCCESS;
    }

    private static int telemetrySet(CommandSourceStack source, boolean value) {
        FlightTelemetry.setEnabled(value);
        source.sendSuccess(() -> Lang.tr(value ? "command.telemetry.on" : "command.telemetry.off"), true);
        return Command.SINGLE_SUCCESS;
    }

    private static int telemetryEvery(CommandSourceStack source, int ticks) {
        FlightTelemetry.setInterval(ticks);
        source.sendSuccess(() -> Lang.tr("command.telemetry.every", FlightTelemetry.interval()), true);
        return Command.SINGLE_SUCCESS;
    }
}
