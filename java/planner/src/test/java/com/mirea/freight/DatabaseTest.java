package com.mirea.freight;

import com.mirea.freight.application.*;
import com.mirea.freight.model.Request;
import com.mirea.freight.persistence.DbConfig;
import com.mirea.freight.pricing.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.nio.file.*;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "KT4_DB_TESTS", matches = "true")
final class DatabaseTest {
    private DbConfig admin;
    private DbConfig config;
    private String schema;
    private DatabasePlanner planner;

    @BeforeEach
    void setUp() throws Exception {
        admin = DbConfig.fromEnvironment();
        schema = "kt4_test_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection c = admin.open(); Statement s = c.createStatement()) {
            s.execute("CREATE SCHEMA " + schema);
        }
        String base = System.getenv("DB_URL");
        if (base.contains("currentSchema=")) throw new IllegalArgumentException("Для тестов DB_URL должен быть без currentSchema");
        config = new DbConfig(base + (base.contains("?") ? "&" : "?") + "currentSchema=" + schema + ",public",
                System.getenv("DB_USER"), System.getenv("DB_PASSWORD"));
        try (Connection c = config.open(); Statement s = c.createStatement()) {
            s.execute(Files.readString(Path.of("../../db/schema.sql")));
            s.execute(Files.readString(Path.of("../../db/seed.sql")));
        }
        planner = new DatabasePlanner(config);
    }

    @AfterEach
    void tearDown() throws Exception {
        if (schema != null && schema.matches("kt4_test_[a-f0-9]{32}")) {
            try (Connection c = admin.open(); Statement s = c.createStatement()) {
                s.execute("DROP SCHEMA " + schema + " CASCADE");
            }
        }
    }

    private List<Request> incoming() throws Exception {
        return new JsonStore().loadIncoming(Path.of("data/incoming.json"), planner.readFleet().bodyTypes());
    }

    private Request first() throws Exception { return incoming().getFirst(); }

    private Request changed(Request r, Double mass, String address, LocalDateTime received, Integer client) {
        return new Request(null, client, r.bodyTypeId(), received, address, r.unloadingAddress(),
                r.loadingTime(), r.deliveryDeadline(), mass, r.cargoVolumeM3(), r.places(), r.packaging(),
                r.dangerous(), r.temperatureMode(), r.distanceKm(), null);
    }

    private long count(String table) throws SQLException {
        if (!Set.of("request", "trip", "trip_driver", "client").contains(table)) throw new IllegalArgumentException();
        try (Connection c = config.open(); Statement s = c.createStatement();
             ResultSet r = s.executeQuery("SELECT count(*) FROM " + table)) {
            r.next(); return r.getLong(1);
        }
    }

    private void sql(String sql) throws SQLException {
        try (Connection c = config.open(); Statement s = c.createStatement()) { s.execute(sql); }
    }

    private void counts(long requests, long trips, long crew) throws SQLException {
        assertEquals(requests, count("request"));
        assertEquals(trips, count("trip"));
        assertEquals(crew, count("trip_driver"));
    }

    private void sqlState(String expected, String sql) {
        SQLException error = assertThrows(SQLException.class, () -> sql(sql));
        assertEquals(expected, error.getSQLState());
    }

    @Test void t01_allOperationsOnSixRequests() throws Exception {
        List<PlanningResult> results = new ArrayList<>();
        for (Request r : incoming()) results.add(planner.process(r));
        assertEquals(List.of("рейс запланирован", "ожидает сведений", "отклонена", "на согласовании", "на согласовании", "отклонена"),
                results.stream().map(PlanningResult::status).toList());
        PlanningResult first = results.getFirst();
        assertEquals(1, first.vehicle().vehicleId());
        assertEquals(1, first.driver().driverId());
        assertEquals(LocalDateTime.of(2026, 10, 27, 10, 10), first.end());
        assertEquals(57400.0, first.cost());
        counts(9, 4, 4);
        assertEquals(57400.0, planner.readFleet().trips().getLast().cost());
    }

    @Test void t02_missingReceivedDateIsSavedAsIncomplete() throws Exception {
        Request r = first();
        PlanningResult result = planner.process(changed(r, r.cargoMassT(), r.loadingAddress(), null, r.clientId()));
        assertEquals("ожидает сведений", result.status());
        assertTrue(result.problems().contains("не указано: дата приема"));
        assertNull(planner.readFleet().requests().getLast().receivedAt());
        counts(4, 3, 3);
    }

    @Test void t03_zeroMassDoesNotChangeDatabase() throws Exception {
        Request r = first();
        assertThrows(IllegalArgumentException.class, () -> planner.process(changed(r, 0.0, r.loadingAddress(), r.receivedAt(), r.clientId())));
        counts(3, 3, 3);
    }

    @Test void t04_unknownClientDoesNotChangeDatabase() throws Exception {
        Request r = first();
        assertThrows(IllegalArgumentException.class, () -> planner.process(changed(r, r.cargoMassT(), r.loadingAddress(), r.receivedAt(), 999)));
        counts(3, 3, 3);
    }

    @Test void t05_noWorkingVehicle() throws Exception {
        sql("UPDATE vehicle SET tech_state = 'неисправен'");
        PlanningResult result = planner.process(first());
        assertEquals("отклонена", result.status());
        assertTrue(result.problems().getFirst().contains("автомобиля"));
        counts(4, 3, 3);
    }

    @Test void t06_exactCapacityAndVolumeAreAllowed() throws Exception {
        sql("UPDATE vehicle SET capacity_t = 18, volume_m3 = 70 WHERE vehicle_id = 1");
        PlanningResult result = planner.process(first());
        assertEquals(1, result.vehicle().vehicleId());
        assertNotNull(result.trip());
        counts(4, 4, 4);
    }

    @Test void t07_vehicleIsFreeAtExactArrival() throws Exception {
        sql("INSERT INTO trip VALUES (4, 1, 1, '2026-10-25 08:00', '2026-10-26 08:00', 100, 'запланирован')");
        Fleet fleet = planner.readFleet();
        Request r = first();
        assertEquals(1, fleet.selectVehicle(r, r.loadingTime(), r.loadingTime().plusHours(30)).vehicleId());
        assertNull(fleet.selectVehicle(r, r.loadingTime().minusMinutes(1), r.loadingTime().plusHours(30)));
    }

    @Test void t08_tariffBoundaryUsesNextBand() throws Exception {
        Planner algorithm = new Planner(planner.readFleet(), new StandardCostRule(), new DangerousCostRule());
        Request r = first();
        for (double[] example : new double[][]{{300, 24000}, {700, 49000}}) {
            Request q = new Request(null, r.clientId(), 1, r.receivedAt(), r.loadingAddress(), r.unloadingAddress(),
                    r.loadingTime(), r.deliveryDeadline(), 18.0, 70.0, 33, "паллеты", false, "", example[0], null);
            assertEquals(example[1], algorithm.calcCost(q).cost());
        }
        counts(3, 3, 3);
    }

    @Test void t09_emptyTariffsRequireApproval() throws Exception {
        sql("DELETE FROM tariff");
        PlanningResult result = planner.process(first());
        assertEquals("на согласовании", result.status());
        assertNull(result.cost());
        counts(4, 3, 3);
    }

    @Test void t10_expiredPermitsRejectDriver() throws Exception {
        sql("UPDATE driver_permit SET valid_until = '2020-01-01'");
        PlanningResult result = planner.process(first());
        assertEquals("отклонена", result.status());
        assertTrue(result.problems().getFirst().contains("водителя"));
        counts(4, 3, 3);
    }

    @Test void t11_permitValidOnArrivalDay() throws Exception {
        sql("UPDATE driver_permit SET valid_until = '2026-10-27' WHERE driver_id = 1");
        PlanningResult result = planner.process(first());
        assertEquals(1, result.driver().driverId());
        counts(4, 4, 4);
    }

    @Test void t12_dangerousCargoDoesNotCreateTripBeforeApproval() throws Exception {
        PlanningResult result = planner.process(incoming().get(3));
        assertEquals("на согласовании", result.status());
        assertEquals(45000.0, result.cost());
        counts(4, 3, 3);
    }

    @Test void t13_assignmentFailureRollsBackAllThreeInserts() throws Exception {
        sql("ALTER TABLE trip_driver ADD CONSTRAINT test_reject_new_trip CHECK (trip_id < 4)");
        SQLException error = assertThrows(SQLException.class, () -> planner.process(first()));
        assertEquals("23514", error.getSQLState());
        counts(3, 3, 3);
    }

    @Test void t14_foreignKeyPreventsDeletingUsedClient() throws Exception {
        sqlState("23503", "DELETE FROM client WHERE client_id = 1");
        assertEquals(3, count("client"));
        counts(3, 3, 3);
    }

    @Test void t15_checkRejectsZeroMassDirectlyInSql() throws Exception {
        sqlState("23514", "UPDATE request SET cargo_mass_t = 0 WHERE request_id = 1");
        assertEquals(17.0, planner.readFleet().requests().getFirst().cargoMassT());
    }

    @Test void t16_uniqueLicenseNumber() throws Exception {
        sqlState("23505", "UPDATE driver SET license_number = '77 01 100001' WHERE driver_id = 2");
        assertEquals("77 01 100002", planner.readFleet().drivers().get(1).licenseNumber());
    }

    @Test void t17_tariffOverlapIsRejected() throws Exception {
        sqlState("23P01", "INSERT INTO tariff VALUES (99, 1, 200, 400, 90, 9000, 20)");
        assertEquals(4, planner.readFleet().tariffIndex().get(1).size());
    }

    @Test void t18_vehicleOverlapIsRejected() throws Exception {
        sqlState("23P01", "INSERT INTO trip VALUES (4, 1, 2, '2026-10-26 07:00', '2026-10-26 10:00', 100, 'запланирован')");
        counts(3, 3, 3);
    }

    @Test void t19_parametersStoreSqlLikeTextLiterally() throws Exception {
        Request r = first();
        String address = "Москва'); DROP TABLE client; --";
        planner.process(changed(r, r.cargoMassT(), address, r.receivedAt(), r.clientId()));
        assertEquals(address, planner.readFleet().requests().getLast().loadingAddress());
        assertEquals(3, count("client"));
        counts(4, 4, 4);
    }

    @Test void t20_newConnectionReadsSavedState() throws Exception {
        planner.process(first());
        Fleet afterRestart = new DatabasePlanner(config).readFleet();
        assertEquals("рейс запланирован", afterRestart.requests().getLast().status());
        assertEquals(4, afterRestart.trips().getLast().requestId());
        assertEquals(1, afterRestart.tripDrivers().getLast().driverId());
    }

    @Test void t21_concurrentPlannersDoNotReserveSameVehicle() throws Exception {
        Request a = first();
        Request b = first();
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            CountDownLatch start = new CountDownLatch(1);
            Callable<PlanningResult> one = () -> { start.await(); return new DatabasePlanner(config).process(a); };
            Callable<PlanningResult> two = () -> { start.await(); return new DatabasePlanner(config).process(b); };
            Future<PlanningResult> f1 = pool.submit(one);
            Future<PlanningResult> f2 = pool.submit(two);
            start.countDown();
            List<String> statuses = List.of(f1.get(20, TimeUnit.SECONDS).status(), f2.get(20, TimeUnit.SECONDS).status());
            assertEquals(1, Collections.frequency(statuses, "рейс запланирован"));
            assertEquals(1, Collections.frequency(statuses, "отклонена"));
        }
        counts(5, 4, 4);
    }

    @Test void t22_excessPrecisionIsRejectedBeforeInsert() throws Exception {
        Request r = first();
        assertThrows(IllegalArgumentException.class, () -> planner.process(changed(r, 18.0001, r.loadingAddress(), r.receivedAt(), r.clientId())));
        counts(3, 3, 3);
    }
}
