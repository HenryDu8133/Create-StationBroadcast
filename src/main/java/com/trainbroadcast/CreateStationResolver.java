package com.trainbroadcast;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import com.simibubi.create.Create;
import com.simibubi.create.content.trains.entity.Train;
import com.simibubi.create.content.trains.graph.EdgePointType;
import com.simibubi.create.content.trains.graph.TrackGraph;
import com.simibubi.create.content.trains.schedule.Schedule;
import com.simibubi.create.content.trains.schedule.ScheduleEntry;
import com.simibubi.create.content.trains.schedule.destination.DestinationInstruction;
import com.simibubi.create.content.trains.station.GlobalStation;

import net.minecraft.server.MinecraftServer;

public final class CreateStationResolver {

    private CreateStationResolver() {
    }

    public static List<String> collectStationNames(MinecraftServer server) {
        if (server == null)
            return List.of();

        Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);

        for (TrackGraph graph : Create.RAILWAYS.trackNetworks.values()) {
            for (GlobalStation station : graph.getPoints(EdgePointType.STATION))
                addName(names, station == null ? null : station.name);
        }

        for (Train train : Create.RAILWAYS.trains.values()) {
            if (train == null)
                continue;
            GlobalStation current = train.getCurrentStation();
            if (current != null)
                addName(names, current.name);
            if (train.navigation != null && train.navigation.destination != null)
                addName(names, train.navigation.destination.name);
            addScheduleStations(names, train.runtime == null ? null : train.runtime.schedule);
        }

        return List.copyOf(names);
    }

    private static void addScheduleStations(Set<String> names, Schedule schedule) {
        if (schedule == null)
            return;
        for (ScheduleEntry entry : schedule.entries) {
            if (entry.instruction instanceof DestinationInstruction destinationInstruction)
                addName(names, destinationInstruction.getFilter().replace("*", "").trim());
        }
    }

    private static void addName(Set<String> names, String name) {
        if (name == null)
            return;
        String trimmed = name.trim();
        if (!trimmed.isEmpty())
            names.add(trimmed);
    }
}
