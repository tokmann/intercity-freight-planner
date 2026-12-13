package com.mirea.freight.application;

import com.mirea.freight.model.Request;
import com.mirea.freight.persistence.DbConfig;
import com.mirea.freight.persistence.PgStore;
import com.mirea.freight.pricing.DangerousCostRule;
import com.mirea.freight.pricing.StandardCostRule;
import java.math.BigDecimal;
import java.sql.*;
import java.util.List;

public final class DatabasePlanner {
    private final DbConfig config;

    public DatabasePlanner(DbConfig config) { this.config = config; }

    public Fleet readFleet() throws SQLException {
        try (Connection connection = config.open()) {
            connection.setAutoCommit(false);
            connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            connection.setReadOnly(true);
            Fleet fleet = new PgStore(connection).loadFleet();
            connection.commit();
            return fleet;
        }
    }

    public PlanningResult process(Request request) throws SQLException {
        try (Connection connection = config.open()) {
            connection.setAutoCommit(false);
            try {
                // Один планировщик изменяет журнал за раз: подбор и запись используют одно состояние.
                try (Statement lock = connection.createStatement()) {
                    lock.execute("LOCK TABLE request, trip, trip_driver IN SHARE ROW EXCLUSIVE MODE");
                }
                PgStore store = new PgStore(connection);
                Fleet fleet = store.loadFleet();
                validate(request, fleet);
                PlanningResult result = new Planner(fleet, new StandardCostRule(), new DangerousCostRule()).process(request);
                store.save(result);
                connection.commit();
                return result;
            } catch (SQLException | RuntimeException error) {
                try { connection.rollback(); }
                catch (SQLException rollbackError) { error.addSuppressed(rollbackError); }
                throw error;
            }
        }
    }

    private void validate(Request request, Fleet fleet) {
        if (request.requestId() != null) throw new IllegalArgumentException("Заявка уже зарегистрирована");
        checkNumber(request.cargoMassT(), "масса груза");
        checkNumber(request.cargoVolumeM3(), "объем груза");
        checkNumber(request.distanceKm(), "расстояние");
        List<String> invalid = request.checkCompleteness(fleet.clients(), fleet.bodyTypes()).stream()
                .filter(problem -> !problem.startsWith("не указано:")).toList();
        if (!invalid.isEmpty()) throw new IllegalArgumentException(String.join("; ", invalid));
    }

    private void checkNumber(Double value, String field) {
        if (value != null && (!Double.isFinite(value) || value <= 0 || value >= 1_000_000_000
                || BigDecimal.valueOf(value).stripTrailingZeros().scale() > 3)) {
            throw new IllegalArgumentException("Неверное значение: " + field + "; нужны положительное число и не более 3 знаков после запятой");
        }
    }
}
