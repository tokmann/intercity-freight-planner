package com.mirea.freight.persistence;

import com.mirea.freight.application.Fleet;
import com.mirea.freight.application.PlanningResult;
import com.mirea.freight.model.*;
import com.mirea.freight.model.Driver;
import java.math.BigDecimal;
import java.sql.*;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

public final class PgStore {
    private final Connection connection;

    public PgStore(Connection connection) { this.connection = connection; }

    public Fleet loadFleet() throws SQLException {
        Map<Integer, Client> clients = new LinkedHashMap<>();
        for (Client value : read("SELECT * FROM client ORDER BY client_id", r -> new Client(
                r.getInt("client_id"), r.getString("name"), r.getString("inn"),
                r.getString("contact_person"), r.getString("phone"), r.getString("email")))) {
            clients.put(value.clientId(), value);
        }
        Map<Integer, BodyType> bodies = new LinkedHashMap<>();
        for (BodyType value : read("SELECT * FROM body_type ORDER BY body_type_id",
                r -> new BodyType(r.getInt("body_type_id"), r.getString("name")))) {
            bodies.put(value.bodyTypeId(), value);
        }
        List<Permit> permits = read("SELECT * FROM permit ORDER BY permit_id",
                r -> new Permit(r.getInt("permit_id"), r.getString("code"), r.getString("name")));
        List<Vehicle> vehicles = read("SELECT * FROM vehicle ORDER BY vehicle_id", r -> new Vehicle(
                r.getInt("vehicle_id"), r.getInt("body_type_id"), r.getInt("required_permit_id"),
                r.getString("plate"), r.getString("model"), r.getDouble("capacity_t"),
                r.getDouble("volume_m3"), r.getString("tech_state")));
        List<Driver> drivers = read("SELECT * FROM driver ORDER BY driver_id", r -> new Driver(
                r.getInt("driver_id"), r.getString("last_name"), r.getString("first_name"),
                r.getString("middle_name"), r.getString("phone"), r.getString("license_number")));
        List<DriverPermit> driverPermits = read("SELECT * FROM driver_permit ORDER BY driver_id, permit_id",
                r -> new DriverPermit(r.getInt("driver_id"), r.getInt("permit_id"),
                        r.getObject("valid_until", LocalDate.class)));
        List<Tariff> tariffs = read("SELECT * FROM tariff ORDER BY body_type_id, dist_from_km", r -> new Tariff(
                r.getInt("tariff_id"), r.getInt("body_type_id"), r.getDouble("dist_from_km"),
                r.getDouble("dist_to_km"), r.getDouble("rate_per_km"), r.getDouble("min_cost"),
                r.getDouble("danger_surcharge_pct")));
        List<Request> requests = read("SELECT * FROM request ORDER BY request_id", r -> request(r, bodies));
        List<Trip> trips = read("SELECT * FROM trip ORDER BY trip_id", r -> new Trip(
                r.getInt("trip_id"), r.getInt("request_id"), r.getInt("vehicle_id"),
                r.getObject("departure_time", LocalDateTime.class), r.getObject("arrival_time", LocalDateTime.class),
                r.getDouble("cost"), r.getString("status")));
        List<TripDriver> crew = read("SELECT * FROM trip_driver ORDER BY trip_id, driver_id", r -> new TripDriver(
                r.getInt("trip_id"), r.getInt("driver_id"), r.getString("role")));
        return new Fleet(clients, bodies, permits, vehicles, drivers, driverPermits, tariffs, requests, trips, crew);
    }

    public void save(PlanningResult result) throws SQLException {
        Request q = result.request();
        execute("""
                INSERT INTO request (request_id, client_id, body_type_id, received_at,
                    loading_address, unloading_address, loading_time, delivery_deadline,
                    cargo_mass_t, cargo_volume_m3, places, packaging, dangerous,
                    temperature_mode, distance_km, status)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, q.requestId(), q.clientId(), q.bodyTypeId(), q.receivedAt(),
                q.loadingAddress(), q.unloadingAddress(), q.loadingTime(), q.deliveryDeadline(),
                decimal(q.cargoMassT()), decimal(q.cargoVolumeM3()), q.places(), q.packaging(),
                q.dangerous(), q.temperatureMode(), decimal(q.distanceKm()), q.status());
        Trip trip = result.trip();
        if (trip != null) {
            execute("""
                    INSERT INTO trip (trip_id, request_id, vehicle_id, departure_time, arrival_time, cost, status)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """, trip.tripId(), trip.requestId(), trip.vehicleId(), trip.departureTime(),
                    trip.arrivalTime(), decimal(trip.cost()), trip.status());
            execute("INSERT INTO trip_driver (trip_id, driver_id, role) VALUES (?, ?, ?)",
                    trip.tripId(), result.driver().driverId(), "основной");
        }
    }

    private Request request(ResultSet r, Map<Integer, BodyType> bodies) throws SQLException {
        Integer body = r.getObject("body_type_id", Integer.class);
        boolean refrigerator = body != null && "Рефрижератор".equals(bodies.get(body).name());
        Integer id = r.getObject("request_id", Integer.class);
        Integer client = r.getObject("client_id", Integer.class);
        LocalDateTime received = r.getObject("received_at", LocalDateTime.class);
        String from = r.getString("loading_address");
        String to = r.getString("unloading_address");
        LocalDateTime loading = r.getObject("loading_time", LocalDateTime.class);
        LocalDateTime deadline = r.getObject("delivery_deadline", LocalDateTime.class);
        Double mass = number(r, "cargo_mass_t");
        Double volume = number(r, "cargo_volume_m3");
        Integer places = r.getObject("places", Integer.class);
        String packaging = r.getString("packaging");
        boolean dangerous = r.getBoolean("dangerous");
        String temperature = r.getString("temperature_mode");
        Double distance = number(r, "distance_km");
        String status = r.getString("status");
        return refrigerator
                ? new RefrigeratedRequest(id, client, body, received, from, to, loading, deadline,
                        mass, volume, places, packaging, dangerous, temperature, distance, status)
                : new Request(id, client, body, received, from, to, loading, deadline,
                        mass, volume, places, packaging, dangerous, temperature, distance, status);
    }

    private static BigDecimal decimal(Double value) { return value == null ? null : BigDecimal.valueOf(value); }
    private static Double number(ResultSet r, String field) throws SQLException {
        BigDecimal value = r.getBigDecimal(field);
        return value == null ? null : value.doubleValue();
    }

    private void execute(String sql, Object... values) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) statement.setObject(i + 1, values[i]);
            statement.executeUpdate();
        }
    }

    private <T> List<T> read(String sql, RowMapper<T> mapper) throws SQLException {
        List<T> result = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet rows = statement.executeQuery()) {
            while (rows.next()) result.add(mapper.map(rows));
        }
        return result;
    }

    @FunctionalInterface
    private interface RowMapper<T> { T map(ResultSet row) throws SQLException; }
}
