package com.mirea.freight.application;

import com.mirea.freight.model.*;
import com.mirea.freight.pricing.*;
import com.mirea.freight.persistence.DbConfig;
import java.sql.SQLException;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

public final class ConsoleApp {
    public static void main(String[] args) {
        System.setOut(new PrintStream(System.out, true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(System.err, true, StandardCharsets.UTF_8));
        try { new ConsoleApp().run(args); }
        catch (IOException | IllegalArgumentException e) {
            System.err.println("Ошибка входных данных: " + e.getMessage()); System.exit(1);
        }
        catch (SQLException e) {
            System.err.println("Ошибка БД (SQLSTATE " + e.getSQLState() + "): операция не выполнена");
            System.exit(2);
        }
    }

    public void run(String[] args) throws IOException, SQLException {
        Path incomingPath = Path.of("data/incoming.json");
        boolean list = false;
        for (int i = 0; i < args.length; i++) {
            if ("--incoming".equals(args[i]) && i + 1 < args.length) incomingPath = Path.of(args[++i]);
            else if ("--list".equals(args[i]) && args.length == 1) list = true;
            else throw new IllegalArgumentException("Использование: java -jar planner.jar [--incoming путь | --list]");
        }
        DatabasePlanner planner = new DatabasePlanner(DbConfig.fromEnvironment());
        Fleet fleet = planner.readFleet();
        if (list) {
            for (Request request : fleet.requests()) {
                System.out.println("Заявка № " + request.requestId() + ": " + request.status());
            }
            for (Trip trip : fleet.trips()) {
                System.out.println("Рейс № " + trip.tripId() + ": заявка № " + trip.requestId()
                        + ", автомобиль № " + trip.vehicleId() + ", стоимость "
                        + String.format(Locale.ROOT, "%.2f", trip.cost()));
            }
            return;
        }
        JsonStore store = new JsonStore();
        List<PlanningResult> results = new ArrayList<>();
        for (Request request : store.loadIncoming(incomingPath,fleet.bodyTypes())) {
            PlanningResult result = planner.process(request); results.add(result);
            System.out.println(String.join("\n", resultLines(result,fleet))); System.out.println();
        }
        System.out.println("Итог:");
        for (PlanningResult result : results) System.out.println("  заявка № " + result.request().requestId() + ": " + result.status());
    }

    public List<String> resultLines(PlanningResult result, Fleet fleet) {
        Request q = result.request();
        Client c = q.clientId() == null ? null : fleet.clients().get(q.clientId());
        List<String> lines = new ArrayList<>();
        String received = q.receivedAt() == null ? "дата приема не указана" : "от " + dt(q.receivedAt());
        lines.add("Заявка № " + q.requestId() + " " + received + ", " + (c == null ? "клиент не указан" : c.name()));
        if (q.loadingAddress() != null && !q.loadingAddress().isEmpty() && q.unloadingAddress() != null && !q.unloadingAddress().isEmpty()) {
            String tail = q.distanceKm() == null || q.distanceKm() == 0 ? "" : " (" + number(q.distanceKm()) + " км)";
            lines.add("  Маршрут: " + q.loadingAddress() + " -> " + q.unloadingAddress() + tail);
        }
        if (q.cargoMassT() != null && q.cargoMassT() != 0 && q.cargoVolumeM3() != null && q.cargoVolumeM3() != 0) {
            lines.add("  Груз: " + number(q.cargoMassT()) + " т, " + number(q.cargoVolumeM3()) + " м3" + (q.dangerous() ? ", опасный" : ""));
        }
        if (result.start() != null) {
            long minutes = (long) Math.rint(Duration.between(result.start(),result.end()).toNanos() / 60_000_000_000.0);
            lines.add("  Время в пути: " + minutes / 60 + " ч " + String.format(Locale.ROOT,"%02d",minutes % 60)
                    + " мин (погрузка " + dt(result.start()) + ", прибытие " + dt(result.end()) + ")");
        }
        Vehicle v = result.vehicle(); Driver d = result.driver();
        if (v != null) lines.add("  Автомобиль: " + v.model() + ", " + v.plate() + " (" + number(v.capacityT()) + " т, " + number(v.volumeM3()) + " м3)");
        if (d != null) lines.add("  Водитель: " + d.shortName() + ", тел. " + d.phone());
        if (result.cost() != null) lines.add("  Стоимость: " + String.format(Locale.US,"%,.2f",result.cost()).replace(',',' ').replace('.',',') + " руб.");
        lines.add("  Статус: " + result.status());
        for (String problem : result.problems()) lines.add("    - " + problem);
        Trip t = result.trip();
        if (t != null) {
            lines.add("  Рейсовое задание № " + t.tripId() + ":");
            lines.add("    водитель " + d.shortName() + ", автомобиль " + v.plate());
            lines.add("    погрузка " + dt(t.departureTime()) + ": " + q.loadingAddress());
            lines.add("    выгрузка до " + dt(q.deliveryDeadline()) + ", расчетное прибытие " + dt(t.arrivalTime()) + ": " + q.unloadingAddress());
            lines.add("    контакт грузоотправителя: " + c.contactPerson() + ", " + c.phone());
        }
        return lines;
    }

    private String dt(LocalDateTime value) { return value == null ? "не указана" : value.format(DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")); }
    private String number(double value) {
        String[] parts = String.format(Locale.ROOT, "%.6g", value).split("e", 2);
        String mantissa = parts[0];
        if (mantissa.contains(".")) mantissa = mantissa.replaceFirst("0+$", "").replaceFirst("\\.$", "");
        return (mantissa + (parts.length == 2 ? "e" + parts[1] : "")).replace('.', ',');
    }
}
