-- Q1. Число записей: до запуска 3/3/3, после шести заявок 9/4/4.
SELECT (SELECT count(*) FROM request) AS requests,
       (SELECT count(*) FROM trip) AS trips,
       (SELECT count(*) FROM trip_driver) AS assignments;

-- Q2. Заявки и сохраненные статусы.
SELECT request_id, client_id, body_type_id, distance_km, status
FROM request ORDER BY request_id;

-- Q3. Рейсовые задания с автомобилями и экипажем.
SELECT t.trip_id, t.request_id, v.plate,
       d.last_name || ' ' || d.first_name AS driver,
       t.departure_time, t.arrival_time, t.cost, td.role
FROM trip t JOIN vehicle v USING (vehicle_id)
JOIN trip_driver td USING (trip_id) JOIN driver d USING (driver_id)
ORDER BY t.trip_id, d.driver_id;

-- Q4. Нет рейсов без назначения водителя: ожидается 0 строк.
SELECT t.trip_id FROM trip t
WHERE NOT EXISTS (SELECT 1 FROM trip_driver td WHERE td.trip_id = t.trip_id);

-- Q5. Нет пересечений рейсов одного автомобиля: ожидается 0 строк.
SELECT a.trip_id, b.trip_id FROM trip a JOIN trip b
ON a.trip_id < b.trip_id AND a.vehicle_id = b.vehicle_id
AND a.departure_time < b.arrival_time AND b.departure_time < a.arrival_time;

-- Q6. Тариф на точной нижней границе 300 км: 24000.00.
SELECT tariff_id, greatest(300 * rate_per_km, min_cost) AS cost
FROM tariff WHERE body_type_id = 1 AND 300 >= dist_from_km AND 300 < dist_to_km;

-- Q7. Фактические ограничения и индексы физической модели.
SELECT conrelid::regclass AS table_name, conname, pg_get_constraintdef(oid)
FROM pg_constraint WHERE connamespace = 'public'::regnamespace
ORDER BY conrelid::regclass::text, conname;
SELECT tablename, indexname, indexdef FROM pg_indexes
WHERE schemaname = 'public' ORDER BY tablename, indexname;
